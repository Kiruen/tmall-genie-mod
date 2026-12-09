"""Lightweight persistent Capclip Sync client for Tmall Genie."""
from __future__ import annotations

import asyncio
import json
import mimetypes
import re
import time
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List, Optional
from urllib.parse import urlparse

import aiohttp

DATA_DIR = Path(__file__).resolve().parent.parent / "data"
GALLERY_DIR = DATA_DIR / "gallery"
CONFIG_FILE = DATA_DIR / "capclip_config.json"
HISTORY_FILE = DATA_DIR / "capclip_history.json"

DEFAULT_CONFIG: Dict[str, Any] = {
    "enabled": True,
    "server_url": "ws://47.101.47.127:57032/ws",
    "group_id": "default",
    "client_id": "TmallGenie-TG_Z02",
    "auto_save_images": True,
}


class CapclipSyncClient:
    def __init__(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        GALLERY_DIR.mkdir(parents=True, exist_ok=True)
        self.config: Dict[str, Any] = self._load_config()
        self.history: List[Dict[str, Any]] = self._load_history()
        self.connected: bool = False
        self.last_error: str = ""
        self.last_seq: int = 0
        self._task: Optional[asyncio.Task] = None
        self._ws: Optional[aiohttp.ClientWebSocketResponse] = None
        self._session: Optional[aiohttp.ClientSession] = None
        self._stop_event = asyncio.Event()
        self._reconnect_event = asyncio.Event()

    def _load_config(self) -> Dict[str, Any]:
        cfg = dict(DEFAULT_CONFIG)
        if CONFIG_FILE.exists():
            try:
                cfg.update(json.loads(CONFIG_FILE.read_text(encoding="utf-8")))
            except Exception:
                pass
        return cfg

    def _save_config(self) -> None:
        CONFIG_FILE.write_text(json.dumps(self.config, ensure_ascii=False, indent=2), encoding="utf-8")

    def _load_history(self) -> List[Dict[str, Any]]:
        if HISTORY_FILE.exists():
            try:
                data = json.loads(HISTORY_FILE.read_text(encoding="utf-8"))
                if isinstance(data, list):
                    return data[-60:]
            except Exception:
                pass
        return []

    def _save_history(self) -> None:
        try:
            HISTORY_FILE.write_text(
                json.dumps(self.history[-60:], ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
        except Exception:
            pass

    def _http_base(self) -> str:
        u = urlparse(self.config.get("server_url", DEFAULT_CONFIG["server_url"]))
        scheme = "https" if u.scheme == "wss" else "http"
        return f"{scheme}://{u.netloc}"

    def start(self) -> None:
        if self._task and not self._task.done():
            return
        self._stop_event.clear()
        self._task = asyncio.create_task(self._run_loop())

    async def stop(self) -> None:
        self._stop_event.set()
        self._reconnect_event.set()
        if self._ws and not self._ws.closed:
            await self._ws.close()
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass

    def get_status(self) -> Dict[str, Any]:
        latest = self.history[-1] if self.history else None
        return {
            "enabled": bool(self.config.get("enabled", True)),
            "connected": self.connected,
            "server_url": self.config.get("server_url", ""),
            "group_id": self.config.get("group_id", "default"),
            "client_id": self.config.get("client_id", "TmallGenie-TG_Z02"),
            "auto_save_images": bool(self.config.get("auto_save_images", True)),
            "last_seq": self.last_seq,
            "last_error": self.last_error,
            "count": len(self.history),
            "latest": latest,
        }

    async def update_config(self, patch: Dict[str, Any]) -> Dict[str, Any]:
        for k in ("enabled", "server_url", "group_id", "client_id", "auto_save_images"):
            if k in patch and patch[k] is not None:
                self.config[k] = patch[k]
        self._save_config()
        # Trigger reconnect / pause
        self._reconnect_event.set()
        if self._ws and not self._ws.closed:
            await self._ws.close()
        return self.get_status()

    async def _run_loop(self) -> None:
        while not self._stop_event.is_set():
            self._reconnect_event.clear()
            if not self.config.get("enabled", True):
                self.connected = False
                self.last_error = "已暂停"
                try:
                    await asyncio.wait_for(self._reconnect_event.wait(), timeout=2.0)
                except asyncio.TimeoutError:
                    pass
                continue

            url = (self.config.get("server_url") or "").strip()
            group_id = (self.config.get("group_id") or "default").strip()
            client_id = (self.config.get("client_id") or "TmallGenie-TG_Z02").strip()
            if not url:
                self.connected = False
                self.last_error = "未配置服务器地址"
                await asyncio.sleep(3)
                continue

            try:
                timeout = aiohttp.ClientTimeout(total=None, sock_connect=8, sock_read=None)
                async with aiohttp.ClientSession(timeout=timeout) as session:
                    self._session = session
                    async with session.ws_connect(url, heartbeat=25.0) as ws:
                        self._ws = ws
                        await ws.send_json({
                            "type": "hello",
                            "v": 1,
                            "group_id": group_id,
                            "client_id": client_id,
                            "last_seq": self.last_seq,
                            "receive_history": False,
                        })
                        self.connected = True
                        self.last_error = ""
                        async for msg in ws:
                            if msg.type == aiohttp.WSMsgType.TEXT:
                                await self._handle_message(msg.data)
                            elif msg.type in (aiohttp.WSMsgType.CLOSED, aiohttp.WSMsgType.ERROR):
                                break
            except asyncio.CancelledError:
                break
            except Exception as e:
                self.last_error = str(e)[:120]
            finally:
                self.connected = False
                self._ws = None
                self._session = None

            if not self._stop_event.is_set():
                try:
                    await asyncio.wait_for(self._reconnect_event.wait(), timeout=4.0)
                except asyncio.TimeoutError:
                    pass

    async def _handle_message(self, raw: str) -> None:
        try:
            data = json.loads(raw)
        except Exception:
            return
        mtype = data.get("type")
        if mtype == "welcome":
            seq = int(data.get("last_seq") or 0)
            if seq > self.last_seq:
                self.last_seq = seq
            return
        if mtype == "pong":
            return
        if mtype != "event":
            return

        seq = int(data.get("seq") or 0)
        if seq > self.last_seq:
            self.last_seq = seq
        kind = str(data.get("kind") or "clip")
        sender = str(data.get("from") or "")
        payload = data.get("payload") or {}
        ts_str = datetime.now().strftime("%m-%d %H:%M:%S")

        text = str(payload.get("text") or payload.get("content") or payload.get("message") or "").strip()
        blob_id = str(payload.get("blob_id") or "").strip()
        filename = str(payload.get("filename") or payload.get("name") or "").strip()
        mime = str(payload.get("mime") or "").strip()
        image_url = ""

        if blob_id and self.config.get("auto_save_images", True):
            is_img = mime.startswith("image/") or bool(re.search(r"\.(png|jpe?g|webp|gif|bmp)$", filename, re.I))
            if is_img or kind == "file":
                saved_name = await self._download_blob(blob_id, filename, mime)
                if saved_name:
                    image_url = f"/api/gallery/file/{saved_name}"
                    if not text:
                        text = f"[图片] {filename or saved_name}"

        item = {
            "seq": seq,
            "kind": kind,
            "from": sender,
            "text": text or f"[{kind}]",
            "blob_id": blob_id,
            "filename": filename,
            "image_url": image_url,
            "ts": ts_str,
        }
        self.history.append(item)
        self.history = self.history[-60:]
        self._save_history()

        if self._ws and not self._ws.closed and seq > 0:
            try:
                await self._ws.send_json({"type": "ack", "last_seq": seq})
            except Exception:
                pass

    async def _download_blob(self, blob_id: str, filename: str, mime: str) -> str:
        if not re.fullmatch(r"[0-9a-f]{32}", blob_id):
            return ""
        url = f"{self._http_base()}/api/blob/{blob_id}"
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=15)) as sess:
                async with sess.get(url) as resp:
                    if resp.status != 200:
                        return ""
                    content = await resp.read()
                    ct = resp.headers.get("Content-Type", mime)
                    if not (ct.startswith("image/") or re.search(r"\.(png|jpe?g|webp|gif)$", filename, re.I)):
                        return ""
                    ext = Path(filename).suffix.lower() if filename else ""
                    if ext not in (".jpg", ".jpeg", ".png", ".webp", ".gif"):
                        ext = mimetypes.guess_extension(ct.split(";")[0].strip()) or ".jpg"
                        if ext == ".jpe":
                            ext = ".jpg"
                    safe_name = f"photo_capclip_{int(time.time())}_{blob_id[:6]}{ext}"
                    (GALLERY_DIR / safe_name).write_bytes(content)
                    return safe_name
        except Exception:
            return ""

    async def send_text(self, text: str, kind: str = "clip") -> Dict[str, Any]:
        text = (text or "").strip()
        if not text:
            return {"ok": False, "error": "内容不能为空"}
        if not self._ws or self._ws.closed:
            return {"ok": False, "error": "Capclip 未连接"}
        ts_ms = int(time.time() * 1000)
        await self._ws.send_json({
            "type": "event",
            "event": {
                "kind": kind if kind in ("clip", "chat") else "clip",
                "ts": ts_ms,
                "payload": {"text": text},
            },
        })
        return {"ok": True}

    async def send_file(self, file_path: Path) -> Dict[str, Any]:
        if not file_path.exists():
            return {"ok": False, "error": "文件不存在"}
        if not self._ws or self._ws.closed:
            return {"ok": False, "error": "Capclip 未连接"}
        upload_url = f"{self._http_base()}/api/blob"
        mime = mimetypes.guess_type(file_path.name)[0] or "application/octet-stream"
        form = aiohttp.FormData()
        form.add_field("group_id", self.config.get("group_id", "default"))
        form.add_field("client_id", self.config.get("client_id", "TmallGenie-TG_Z02"))
        form.add_field("file", file_path.read_bytes(), filename=file_path.name, content_type=mime)
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as sess:
            async with sess.post(upload_url, data=form) as resp:
                if resp.status != 200:
                    return {"ok": False, "error": f"上传失败 HTTP {resp.status}"}
                meta = await resp.json()
        await self._ws.send_json({
            "type": "event",
            "event": {
                "kind": "file",
                "ts": int(time.time() * 1000),
                "payload": {
                    "blob_id": meta.get("blob_id", ""),
                    "filename": meta.get("filename", file_path.name),
                    "mime": meta.get("mime", mime),
                    "size": meta.get("size", file_path.stat().st_size),
                },
            },
        })
        return {"ok": True, "meta": meta}
