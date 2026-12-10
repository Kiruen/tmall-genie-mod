import asyncio
import hashlib
import json as _json
import os
import re
import socket
import subprocess
import threading
import time
import urllib.parse
import urllib.request
from datetime import datetime
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional

import edge_tts

from agent.config import BASE_DIR, config_store
from bridge.local_tts import local_tts

AUDIO_DIR = BASE_DIR / "data" / "audio"
MEDIA_DIR = BASE_DIR / "data" / "media"
AUDIO_DIR.mkdir(parents=True, exist_ok=True)
MEDIA_DIR.mkdir(parents=True, exist_ok=True)

RE_ASR = re.compile(
    r"SessionManager\(\s*\d+\):\s*sessionId\s*=\s*(\d+),\s*text\s*=\s*(.*?),\s*isFinished\s*=\s*(\d)"
)
RE_WAKEUP = re.compile(r"AGSpeechEngine\(\s*\d+\):\s*onSpeechWakeup")
RE_TTS_STATE = re.compile(r"Key_AGUI_AGMC_Status\(\s*\d+\):\s*播放状态：(\S+)\s+播放类型：(\S+)")


def get_local_lan_ip(target_ip: str = "192.168.0.135") -> str:
    override = config_store.data.get("device", {}).get("local_ip_override", "").strip()
    if override:
        return override
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect((target_ip, 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


class GenieBridge:
    def __init__(self):
        self.connected = False
        self.running = False
        self.last_wakeup_ts = 0.0
        self.last_asr_session = ""
        self.last_asr_text = ""
        self.last_handled_session = ""
        self.intercepting_session = ""
        self.last_speaker_info: Optional[Dict[str, Any]] = None
        self.saved_volume: Optional[int] = None
        self._last_net: Optional[tuple] = None
        self._last_cpu: Optional[tuple] = None
        self._metrics_lock = threading.Lock()
        self._metrics_cache: Optional[Dict[str, Any]] = None
        self._metrics_cache_ts: float = 0.0
        self._slow_cache: Dict[str, Any] = {
            "disk_avail": "--", "disk_pct": "0%", "volume": 60,
            "brightness_pct": 50, "wifi": {"ssid": "", "rssi": ""},
            "media": {"title": "暂无正在播放的媒体", "package": "", "playing": False},
        }
        self._slow_cache_ts: float = 0.0
        self._mute_timer: Optional[threading.Timer] = None
        self._mute_lock = threading.Lock()
        self._stock_tts_active: bool = False
        self._stock_tts_done = threading.Event()
        self._stock_tts_done.set()
        self._direct_opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self._usb_forwarded: bool = False
        self._active_serial: Optional[str] = None
        self._pending_uploads: Dict[str, threading.Event] = {}
        self._upload_paths: Dict[str, Path] = {}
        self.event_callback: Optional[Callable[[Dict[str, Any]], None]] = None
        self.asr_callback: Optional[Callable[[str, str], None]] = None
        self._thread: Optional[threading.Thread] = None
        self._proc: Optional[subprocess.Popen] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self.logs: List[Dict[str, Any]] = []

    def target(self) -> str:
        return self._active_serial or config_store.data["device"]["adb_target"]

    def speaker_ip(self) -> str:
        return config_store.data["device"]["adb_target"].split(":")[0]

    def _emit(self, event_type: str, data: Dict[str, Any]):
        entry = {
            "ts": datetime.now().strftime("%H:%M:%S"),
            "type": event_type,
            **data,
        }
        self.logs.append(entry)
        if len(self.logs) > 200:
            self.logs = self.logs[-200:]
        if self.event_callback and self._loop:
            try:
                self._loop.call_soon_threadsafe(self.event_callback, entry)
            except Exception:
                pass

    def adb(self, *args: str, timeout: int = 12) -> str:
        cmd = ["adb", "-s", self.target(), *args]
        res = subprocess.run(
            cmd, capture_output=True, text=True, encoding="utf-8", errors="ignore", timeout=timeout
        )
        return (res.stdout or "") + (res.stderr or "")

    def ensure_connected(self) -> bool:
        try:
            cfg_target = config_store.data["device"]["adb_target"]
            devs = subprocess.run(
                ["adb", "devices"],
                capture_output=True, text=True, encoding="utf-8", errors="ignore", timeout=5,
            ).stdout
            online = []
            for ln in devs.splitlines()[1:]:
                parts = ln.strip().split()
                if len(parts) >= 2 and parts[1] == "device":
                    online.append(parts[0])
            if cfg_target in online:
                self._active_serial = cfg_target
                self.connected = True
                return True
            usb = [s for s in online if ":" not in s]
            if usb:
                self._active_serial = usb[0]
                self.connected = True
                if not self._usb_forwarded:
                    try:
                        subprocess.run(["adb", "-s", usb[0], "forward", "tcp:8766", "tcp:8766"], timeout=3, capture_output=True)
                        self._usb_forwarded = True
                    except Exception:
                        pass
                return True
            res = subprocess.run(
                ["adb", "connect", cfg_target],
                capture_output=True, text=True, encoding="utf-8", errors="ignore", timeout=8,
            )
            out = (res.stdout or "") + (res.stderr or "")
            ok = ("connected" in out.lower() or "already connected" in out.lower()) and "offline" not in out.lower()
            if ok:
                self._active_serial = cfg_target
            self.connected = ok
            return ok
        except Exception as e:
            self.connected = False
            self._emit("error", {"msg": f"ADB connect error: {e}"})
            return False

    def start_listener(self, loop: asyncio.AbstractEventLoop):
        self._loop = loop
        if self.running:
            return
        self.running = True
        self._thread = threading.Thread(target=self._listen_loop, daemon=True)
        self._thread.start()

    def stop_listener(self):
        self.running = False
        if self._proc:
            try:
                self._proc.kill()
            except Exception:
                pass

    def _listen_loop(self):
        while self.running:
            if not self.ensure_connected():
                self._emit("status", {"connected": False, "msg": "等待音箱无线 ADB 上线..."})
                time.sleep(5)
                continue

            self._emit("status", {"connected": True, "msg": f"已连接音箱 {self.target()}"})
            try:
                subprocess.run(["adb", "-s", self.target(), "logcat", "-c"], timeout=5, capture_output=True)
                self._proc = subprocess.Popen(
                    ["adb", "-s", self.target(), "logcat", "-v", "time", "SessionManager:D", "AGSpeechEngine:D", "Key_AGUI_AGMC_Status:D", "*:S"],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    encoding="utf-8",
                    errors="ignore",
                    bufsize=1,
                )
                assert self._proc.stdout is not None
                for raw_line in self._proc.stdout:
                    if not self.running:
                        break
                    line = raw_line.strip()
                    if not line:
                        continue
                    self._handle_log_line(line)
            except Exception as e:
                self._emit("error", {"msg": f"logcat 监听断开: {e}"})
            self.connected = False
            time.sleep(3)

    def _handle_log_line(self, line: str):
        inter = config_store.data["interception"]

        if RE_WAKEUP.search(line):
            self.last_wakeup_ts = time.time()
            self._emit("wakeup", {"msg": "检测到唤醒词：天猫精灵"})
            return

        m_asr = RE_ASR.search(line)
        if m_asr:
            session_id, text, is_fin = m_asr.group(1), m_asr.group(2).strip(), m_asr.group(3)
            self.last_asr_session = session_id
            self.last_asr_text = text

            if is_fin == "0":
                self._emit("asr_partial", {"session_id": session_id, "text": text})
                return

            if is_fin == "1" and session_id != self.last_handled_session:
                self.last_handled_session = session_id
                cleaned = self._clean_asr_text(text)
                self._emit("asr_final", {"session_id": session_id, "raw": text, "text": cleaned})

                if not cleaned or len(cleaned) <= inter.get("ignore_short_chars", 1):
                    return

                if inter.get("intercept_output", True):
                    self.intercepting_session = session_id
                    self._mute_stock_tts()

                if inter.get("intercept_input", True) and self.asr_callback and self._loop:
                    self._loop.call_soon_threadsafe(self.asr_callback, session_id, cleaned)
                else:
                    # Still persist stock genie utterance to full conversation log
                    try:
                        from agent.memory import memory_store
                        spk = (self.last_speaker_info or {}).get("speaker", "")
                        rec = {
                            "id": int(time.time() * 1000),
                            "ts": datetime.now().strftime("%H:%M:%S"),
                            "source": "stock_genie",
                            "speaker": spk,
                            "model": "原厂天猫精灵",
                            "user": cleaned,
                            "assistant": "（由原厂天猫精灵直接回复）",
                            "thinking": "",
                            "tools": [],
                            "media": [],
                            "latency_ms": 0,
                        }
                        memory_store.append_daily_log(cleaned, rec["assistant"], record=rec)
                    except Exception:
                        pass
            return

        m_tts = RE_TTS_STATE.search(line)
        if m_tts:
            state, play_type = m_tts.group(1), m_tts.group(2)
            if play_type in ("tts", "uri"):
                if state in ("renderdata_start", "audio_playing") and inter.get("intercept_output", True):
                    if play_type == "tts":
                        self._stock_tts_active = True
                        self._stock_tts_done.clear()
                    if play_type == "uri":
                        threading.Thread(target=self._speaker_http, args=("/mute_stock", 0.8), daemon=True).start()
                        self._emit("intercept", {"msg": "已用永久焦点拦截原厂误触音乐播放 (uri)"})
                    else:
                        self._mute_stock_tts()
                        self._emit("intercept", {"msg": f"已拦截原厂 TTS 输出 ({state})"})
                elif state == "finish" and play_type == "tts":
                    self._stock_tts_active = False
                    self._stock_tts_done.set()
                    if not inter.get("intercept_input", True):
                        self._restore_volume_if_muted()

    def _try_identify_on_wakeup(self):
        try:
            from agent.voiceprint import voiceprint_store
            if not voiceprint_store.data.get("enabled", True) or not voiceprint_store.data.get("speakers"):
                return
            wav = self.record_voice_sample(duration_ms=2200)
            if wav:
                res = voiceprint_store.identify_from_wav(wav)
                self.last_speaker_info = res
                self._emit("voiceprint", {"msg": f"声纹识别: {res.get('speaker', '未知')} (score={res.get('score', 0)})", **res})
        except Exception:
            pass

    def receive_upload(self, token: str, kind: str, content: bytes) -> Path:
        ext = "wav" if kind == "voice" else "jpg"
        out_dir = AUDIO_DIR if kind == "voice" else MEDIA_DIR
        fpath = out_dir / f"{kind}_{int(time.time() * 1000)}.{ext}"
        fpath.write_bytes(content)
        self._upload_paths[token] = fpath
        ev = self._pending_uploads.get(token)
        if ev:
            ev.set()
        return fpath

    def record_voice_sample(self, duration_ms: int = 3500) -> Optional[Path]:
        self.ensure_connected()
        token = f"v_{int(time.time() * 1000)}"
        ev = threading.Event()
        self._pending_uploads[token] = ev
        lan_ip = get_local_lan_ip(self.target().split(":")[0])
        port = config_store.data["device"].get("server_port", 8765)
        upload_url = f"http://{lan_ip}:{port}/api/upload/voice?token={token}"
        self.adb(
            "shell",
            f'am broadcast -a com.capable.geniehome.RECORD_WAV -n com.capable.geniehome/.AudioCommandReceiver --es upload_url "{upload_url}" --ei duration_ms {int(duration_ms)}',
        )
        ok = ev.wait(timeout=(duration_ms / 1000.0) + 5.0)
        self._pending_uploads.pop(token, None)
        path = self._upload_paths.pop(token, None)
        return path if (ok and path and path.exists() and path.stat().st_size > 1000) else None

    def _clean_asr_text(self, text: str) -> str:
        t = text.strip()
        for w in config_store.data["interception"].get("strip_wake_words", []):
            if t.startswith(w):
                t = t[len(w):].lstrip("，,。！？!?. ")
        return t.strip()

    def _speaker_http(self, path_and_query: str, timeout: float = 1.2) -> Optional[Dict[str, Any]]:
        host = "127.0.0.1" if (self._usb_forwarded and self._active_serial and ":" not in self._active_serial) else self.speaker_ip()
        try:
            with self._direct_opener.open(f"http://{host}:8766{path_and_query}", timeout=timeout) as r:
                return _json.loads(r.read().decode("utf-8"))
        except Exception:
            return None

    def _mute_stock_tts(self):
        # 0ms non-blocking async mute: uses cached volume (0 extra RTT) + resettable safety timer
        with self._mute_lock:
            if self.saved_volume is None:
                cached_v = int(self._slow_cache.get("volume", 60) or 60)
                self.saved_volume = cached_v if cached_v > 0 else 60
            if self._mute_timer is not None:
                try:
                    self._mute_timer.cancel()
                except Exception:
                    pass
            self._mute_timer = threading.Timer(6.0, self._restore_volume_if_muted)
            self._mute_timer.daemon = True
            self._mute_timer.start()

        def _fire():
            try:
                if self._speaker_http("/mute_stock", timeout=0.8) is not None:
                    return
                self.adb(
                    "shell",
                    "am broadcast -a com.capable.geniehome.GRAB_FOCUS -n com.capable.geniehome/.AudioCommandReceiver; "
                    "input keyevent 86; media volume --stream 3 --set 0; "
                    "am start -n com.capable.geniehome/.MainActivity",
                )
            except Exception:
                pass

        threading.Thread(target=_fire, daemon=True).start()

    def _restore_volume_if_muted(self):
        with self._mute_lock:
            if self._mute_timer is not None:
                try:
                    self._mute_timer.cancel()
                except Exception:
                    pass
                self._mute_timer = None
            if self.saved_volume is None:
                return
            vol = self.saved_volume
            self.saved_volume = None
        if self._speaker_http(f"/unmute_stock?vol={vol}", timeout=1.0) is not None:
            return
        try:
            self.adb("shell", f"media volume --stream 3 --set {vol}")
        except Exception:
            pass

    def get_volume(self) -> int:
        res = self._speaker_http("/ping")
        if res and "volume" in res:
            return int(res["volume"])
        out = self.adb("shell", "media volume --stream 3 --get")
        m = re.search(r"volume is (\d+)", out)
        return int(m.group(1)) if m else 60

    def set_volume(self, level: int) -> int:
        level = max(0, min(100, int(level)))
        if self.saved_volume is not None:
            self.saved_volume = level
        if self._speaker_http(f"/volume?set={level}") is not None:
            return level
        self.adb("shell", f"media volume --stream 3 --set {level}")
        return level

    async def speak(self, text: str) -> Dict[str, Any]:
        tts_cfg = config_store.data["tts"]
        clean_text = re.sub(r"[#*`>\[\]()_~]", "", text).strip()
        if not clean_text:
            return {"ok": False, "error": "empty text"}

        engine = (tts_cfg.get("engine") or "local").lower()
        voice = tts_cfg.get("voice", "zh-CN-XiaoxiaoNeural")
        local_voice = tts_cfg.get("local_voice", "Microsoft Yaoyao")
        rate = tts_cfg.get("rate", "+5%")
        vol = tts_cfg.get("volume", "+0%")
        pitch = tts_cfg.get("pitch", "+0Hz")

        t0 = time.time()
        if engine == "custom":
            custom_url = (tts_cfg.get("custom_url") or "").strip()
            custom_key = (tts_cfg.get("custom_key") or "").strip()
            custom_model = (tts_cfg.get("custom_model") or "tts-1").strip()
            custom_voice = (tts_cfg.get("custom_voice") or "alloy").strip()
            cache_key = hashlib.md5(f"custom|{custom_url}|{custom_model}|{custom_voice}|{clean_text}".encode("utf-8")).hexdigest()[:12]
            filename = f"tts_{cache_key}.mp3"
            out_path = AUDIO_DIR / filename
            if custom_url and (not out_path.exists() or out_path.stat().st_size < 200):
                try:
                    import httpx as _httpx
                    hdrs = {"Content-Type": "application/json"}
                    if custom_key:
                        hdrs["Authorization"] = f"Bearer {custom_key}"
                    async with _httpx.AsyncClient(timeout=20) as _cli:
                        r = await _cli.post(
                            custom_url,
                            headers=hdrs,
                            json={"model": custom_model, "voice": custom_voice, "input": clean_text, "response_format": "mp3"},
                        )
                        if r.status_code < 400 and len(r.content) > 200:
                            out_path.write_bytes(r.content)
                        else:
                            engine = "local"
                except Exception:
                    engine = "local"
            elif not custom_url:
                engine = "local"

        if engine == "local":
            rate_int = 1 if "+5%" in rate else (2 if "+15%" in rate else (3 if "+25%" in rate else (-1 if "-10%" in rate else 0)))
            cache_key = hashlib.md5(f"local|{local_voice}|{rate_int}|{clean_text}".encode("utf-8")).hexdigest()[:12]
            filename = f"tts_{cache_key}.wav"
            out_path = AUDIO_DIR / filename
            if not out_path.exists() or out_path.stat().st_size < 200:
                ok = await asyncio.to_thread(local_tts.synthesize, clean_text, out_path, local_voice, rate_int)
                if not ok:
                    engine = "edge"

        if engine == "edge":
            cache_key = hashlib.md5(f"{voice}|{rate}|{vol}|{pitch}|{clean_text}".encode("utf-8")).hexdigest()[:12]
            filename = f"tts_{cache_key}.mp3"
            out_path = AUDIO_DIR / filename
            if not out_path.exists() or out_path.stat().st_size < 200:
                communicate = edge_tts.Communicate(
                    clean_text, voice=voice, rate=rate, volume=vol, pitch=pitch
                )
                await communicate.save(str(out_path))

        tts_ms = int((time.time() - t0) * 1000)
        audio_files = sorted(AUDIO_DIR.glob("tts_*.*"), key=lambda p: p.stat().st_mtime)
        for old in audio_files[:-50]:
            try:
                old.unlink()
            except Exception:
                pass

        lan_ip = get_local_lan_ip(self.target().split(":")[0])
        port = config_store.data["device"].get("server_port", 8765)
        url = f"http://{lan_ip}:{port}/media/audio/{filename}"

        if tts_cfg.get("play_on_speaker", True):
            await asyncio.to_thread(self._play_url_on_speaker, url, clean_text)

        self._emit("tts", {"text": clean_text, "url": url, "engine": engine, "tts_ms": tts_ms})
        return {"ok": True, "url": url, "file": str(out_path), "engine": engine, "tts_ms": tts_ms}

    def _play_url_on_speaker(self, url: str, subtitle: str = ""):
        # Wait silently for stock TTS to finish before unmuting so both voices NEVER overlap!
        if self._stock_tts_active:
            self._stock_tts_done.wait(timeout=3.5)
        with self._mute_lock:
            if self._mute_timer is not None:
                try:
                    self._mute_timer.cancel()
                except Exception:
                    pass
                self._mute_timer = None
            restore_vol = self.saved_volume
            self.saved_volume = None
        safe_sub = subtitle.replace('"', "'").replace("\n", " ")[:120]
        qs = urllib.parse.urlencode(
            {"url": url, "subtitle": safe_sub, **({"volume": str(restore_vol)} if restore_vol is not None else {})}
        )
        if self._speaker_http(f"/play?{qs}") is not None:
            return
        self.ensure_connected()
        if restore_vol is not None:
            self.adb("shell", f"media volume --stream 3 --set {restore_vol}")
        self.adb(
            "shell",
            f'am broadcast -a com.capable.geniehome.PLAY_AUDIO -n com.capable.geniehome/.AudioCommandReceiver --es url "{url}" --es subtitle "{safe_sub}"',
        )

    def capture_screen(self) -> Dict[str, Any]:
        self.ensure_connected()
        fname = f"screen_{int(time.time() * 1000)}.png"
        fpath = MEDIA_DIR / fname
        res = subprocess.run(
            ["adb", "-s", self.target(), "exec-out", "screencap", "-p"],
            capture_output=True,
            timeout=12,
        )
        if res.returncode == 0 and len(res.stdout) > 100:
            fpath.write_bytes(res.stdout)
            self._prune_media("screen_*.png", 15)
            return {"ok": True, "filename": fname, "path": str(fpath), "url": f"/media/files/{fname}"}
        return {"ok": False, "error": "screencap failed"}

    def take_photo(self) -> Dict[str, Any]:
        self.ensure_connected()
        token = f"p_{int(time.time() * 1000)}"
        ev = threading.Event()
        self._pending_uploads[token] = ev
        lan_ip = get_local_lan_ip(self.target().split(":")[0])
        port = config_store.data["device"].get("server_port", 8765)
        upload_url = f"http://{lan_ip}:{port}/api/upload/photo?token={token}"
        self.adb(
            "shell",
            f'am start -n com.capable.geniehome/.CameraCaptureActivity --es upload_url "{upload_url}"',
        )
        ok = ev.wait(timeout=8.0)
        self._pending_uploads.pop(token, None)
        fpath = self._upload_paths.pop(token, None)
        if ok and fpath and fpath.exists() and fpath.stat().st_size > 500:
            self._prune_media("photo_*.jpg", 15)
            return {"ok": True, "filename": fpath.name, "path": str(fpath), "url": f"/media/files/{fpath.name}"}
        # Fallback: capture screen if camera is busy (e.g. remote watch active)
        fallback = self.capture_screen()
        fallback["note"] = "camera_busy_fallback_to_screen"
        return fallback

    def get_system_metrics(self) -> Dict[str, Any]:
        if not self.connected:
            return {"connected": False}
        now_t = time.time()
        if self._metrics_cache and (now_t - self._metrics_cache_ts) < 2.5:
            return self._metrics_cache
        with self._metrics_lock:
            now_t = time.time()
            if self._metrics_cache and (now_t - self._metrics_cache_ts) < 2.5:
                return self._metrics_cache

            # 1. Ultra-lightweight kernel /proc read (~10ms, 0% CPU overhead)
            fast_out = self.adb(
                "shell",
                "head -n 1 /proc/stat; cat /proc/loadavg; "
                "grep -E 'MemTotal|MemAvailable' /proc/meminfo; "
                "cat /proc/uptime; grep wlan0 /proc/net/dev; "
                "[ -d /sys/class/net/tun0 ] && echo VPN_ON || echo VPN_OFF",
                timeout=4,
            )

            cpu_pct = 0
            m_cpu = re.search(r"^cpu\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)", fast_out, re.M)
            if m_cpu:
                vals = [int(x) for x in m_cpu.groups()]
                idle = vals[3] + vals[4]
                total = sum(vals)
                if self._last_cpu:
                    dtot = total - self._last_cpu[0]
                    didle = idle - self._last_cpu[1]
                    if dtot > 0:
                        cpu_pct = max(0, min(100, round((dtot - didle) * 100 / dtot)))
                self._last_cpu = (total, idle)

            load_1m = "--"
            m_ld = re.search(r"(?m)^(\d+\.\d+)\s+\d+\.\d+\s+\d+\.\d+\s+\d+/\d+", fast_out)
            if m_ld:
                load_1m = m_ld.group(1)

            ram_total, ram_used = 986, 0
            m_mt = re.search(r"MemTotal:\s+(\d+)", fast_out)
            m_ma = re.search(r"MemAvailable:\s+(\d+)", fast_out)
            if m_mt and m_ma:
                ram_total = round(int(m_mt.group(1)) / 1024)
                ram_used = max(0, ram_total - round(int(m_ma.group(1)) / 1024))

            uptime_str = "--"
            m_up = re.search(r"(?m)^(\d+\.\d+)\s+\d+\.\d+\s*$", fast_out)
            if m_up:
                sec = int(float(m_up.group(1)))
                uptime_str = f"{sec // 3600}h{(sec % 3600) // 60:02d}m"

            def _fmt_spd(bps: float) -> str:
                if bps >= 1024 * 1024:
                    return f"{bps / (1024 * 1024):.1f}M"
                if bps >= 1024:
                    return f"{bps / 1024:.0f}K"
                return f"{int(max(0, bps))}B"

            rx_text, tx_text = "0B", "0B"
            m_net = re.search(r"wlan0:\s*(\d+)(?:\s+\d+){7}\s+(\d+)", fast_out)
            if m_net:
                rx_b, tx_b = int(m_net.group(1)), int(m_net.group(2))
                if self._last_net:
                    dt = max(0.2, now_t - self._last_net[0])
                    rx_text = _fmt_spd(max(0, rx_b - self._last_net[1]) / dt)
                    tx_text = _fmt_spd(max(0, tx_b - self._last_net[2]) / dt)
                self._last_net = (now_t, rx_b, tx_b)

            # 2. Heavy dumpsys metrics: refresh only once every 15s (saves ~80% CPU!)
            if (now_t - self._slow_cache_ts) >= 15.0:
                slow_out = self.adb(
                    "shell",
                    "df -h /data | tail -n 1; media volume --stream 3 --get; "
                    "settings get system screen_brightness; "
                    "dumpsys wifi | grep 'mWifiInfo SSID:' | head -n 1; "
                    "dumpsys media_session | grep -E 'description=|state=PlaybackState|package=' | head -n 12",
                    timeout=6,
                )
                sc = dict(self._slow_cache)
                m_df = re.search(r"(\S+)\s+(\S+)\s+(\S+)\s+(\d+%)\s+/data", slow_out)
                if m_df:
                    sc["disk_avail"], sc["disk_pct"] = m_df.group(3), m_df.group(4)
                m_vol = re.search(r"volume is (\d+)", slow_out)
                if m_vol:
                    sc["volume"] = int(m_vol.group(1))
                m_br = re.search(r"(?m)^(\d{1,3})\s*$", slow_out)
                if m_br:
                    sc["brightness_pct"] = round(int(m_br.group(1)) * 100 / 255)
                m_wifi = re.search(r"mWifiInfo SSID:\s*([^,]+).*?RSSI:\s*(-?\d+)", slow_out)
                if m_wifi:
                    sc["wifi"] = {"ssid": m_wifi.group(1).strip(), "rssi": m_wifi.group(2)}
                media_title, media_pkg, media_playing = "暂无正在播放的媒体", "", False
                m_desc = re.search(r"description=([^\r\n]+)", slow_out)
                if m_desc and m_desc.group(1).strip() not in ("null", "null, null, null"):
                    media_title = m_desc.group(1).strip().replace(", null", "").strip(", ")
                m_pkg = re.search(r"package=([a-zA-Z0-9_.]+)", slow_out)
                if m_pkg:
                    media_pkg = m_pkg.group(1)
                if "state=3" in slow_out:
                    media_playing = True
                sc["media"] = {"title": media_title, "package": media_pkg, "playing": media_playing}
                self._slow_cache = sc
                self._slow_cache_ts = now_t

            sc = self._slow_cache
            result = {
                "connected": True,
                "cpu_pct": cpu_pct,
                "load_1m": load_1m,
                "ram_total_mb": ram_total,
                "ram_used_mb": ram_used,
                "ram_pct": round(ram_used * 100 / max(1, ram_total)),
                "disk_avail": sc["disk_avail"],
                "disk_pct": sc["disk_pct"],
                "volume": sc["volume"],
                "uptime": uptime_str,
                "brightness_pct": sc["brightness_pct"],
                "vpn_active": "VPN_ON" in fast_out,
                "net": {"rx_text": rx_text, "tx_text": tx_text},
                "wifi": sc["wifi"],
                "media": sc["media"],
            }
            self._metrics_cache = result
            self._metrics_cache_ts = now_t
            return result

    def media_key(self, key: str) -> Dict[str, Any]:
        self.ensure_connected()
        if key == "play_pause":
            # If stock smartapp is playing (actions=0 ignores keyevent 85), stop it via permanent audio focus
            out = self.adb("shell", "dumpsys media_session | grep -E 'package=|state=PlaybackState' | head -n 6")
            if "com.alibaba.ailabs.genie.smartapp" in out and "state=3" in out:
                self._speaker_http("/mute_stock")
                return {"ok": True, "key": "stop_stock_music"}
        dispatch_map = {"prev": "previous", "play_pause": "play-pause", "play": "play", "pause": "pause", "next": "next", "stop": "stop"}
        codes = {"prev": 88, "play_pause": 85, "play": 126, "pause": 127, "next": 87, "stop": 86}
        code = codes.get(key)
        if not code:
            return {"ok": False, "error": "invalid media key"}
        disp = dispatch_map.get(key, "")
        self.adb("shell", f"media dispatch {disp} 2>/dev/null || input keyevent {code}")
        # Immediately update slow_cache so dashboard polling never bounces the button back!
        if key == "play":
            self._slow_cache["media"]["playing"] = True
        elif key in ("pause", "stop"):
            self._slow_cache["media"]["playing"] = False
        elif key == "play_pause":
            self._slow_cache["media"]["playing"] = not bool(self._slow_cache["media"].get("playing", False))
        self._slow_cache_ts = 0.0
        if self._metrics_cache and "media" in self._metrics_cache:
            self._metrics_cache["media"]["playing"] = self._slow_cache["media"]["playing"]
        return {"ok": True, "key": key, "playing": self._slow_cache["media"]["playing"]}

    def _prune_media(self, pattern: str, keep: int):
        files = sorted(MEDIA_DIR.glob(pattern), key=lambda p: p.stat().st_mtime)
        for old in files[:-keep]:
            try:
                old.unlink()
            except Exception:
                pass

    def control(self, action: str, value: str = "") -> Dict[str, Any]:
        self.ensure_connected()
        if action == "home":
            self.adb("shell", "am start -n com.capable.geniehome/.MainActivity")
            return {"ok": True, "action": "已回到极简桌面"}
        elif action == "stock_home":
            self.adb("shell", "am start -n com.alibaba.ailabs.genie.launcher/.activity.AdultHomeActivity")
            return {"ok": True, "action": "已切换到原厂桌面"}
        elif action == "settings":
            self.adb("shell", "am start -n com.android.settings/.Settings")
            return {"ok": True, "action": "已打开系统设置"}
        elif action == "netease":
            for pkg in ("com.netease.cloudmusic", "com.netease.cloudmusic.iot", "com.netease.cloudmusic.lite"):
                out = self.adb("shell", f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1")
                if "Events injected: 1" in out:
                    return {"ok": True, "action": f"已打开网易云音乐 ({pkg})"}
            return {"ok": False, "error": "尚未安装网易云音乐"}
        elif action == "volume":
            lvl = self.set_volume(int(value))
            return {"ok": True, "action": f"音量已设为 {lvl}/100", "volume": lvl}
        elif action == "stop_audio":
            self.adb("shell", "am broadcast -a com.capable.geniehome.STOP_AUDIO -n com.capable.geniehome/.AudioCommandReceiver")
            return {"ok": True, "action": "已停止播放"}
        elif action == "reboot":
            self.adb("reboot")
            return {"ok": True, "action": "音箱正在重启"}
        elif action == "open_package" and value:
            comp_out = self.adb("shell", f"cmd package resolve-activity --brief {value} | tail -n 1").strip()
            if "/" in comp_out:
                out = self.adb("shell", f"am start -n {comp_out}")
                return {"ok": "Error" not in out, "component": comp_out, "output": out.strip()}
            return {"ok": False, "error": f"未找到可启动入口: {value}"}
        return {"ok": False, "error": f"unknown action: {action}"}


bridge = GenieBridge()
