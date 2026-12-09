import asyncio
import json
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List, Set

import httpx
from fastapi import FastAPI, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from fastapi.staticfiles import StaticFiles

from agent.alarms import alarm_manager
from agent.config import BASE_DIR, config_store
from agent.engine import agent_engine
from agent.memory import memory_store
from agent.tools import TOOL_SCHEMAS, execute_tool
from agent.voiceprint import voiceprint_store
from bridge.adb_bridge import AUDIO_DIR, MEDIA_DIR, bridge, get_local_lan_ip
from bridge.capclip_sync import CapclipSyncClient, GALLERY_DIR

capclip_client = CapclipSyncClient()

app = FastAPI(title="GenieAI Control Server")
app.mount("/media/audio", StaticFiles(directory=str(AUDIO_DIR)), name="audio")
app.mount("/media/files", StaticFiles(directory=str(MEDIA_DIR)), name="files")

ws_clients: Set[WebSocket] = set()
_main_loop: asyncio.AbstractEventLoop | None = None
_bg_metrics: Dict[str, Any] = {"connected": False}
_bg_task: asyncio.Task | None = None


async def _background_poller():
    global _bg_metrics
    tick = 0
    while True:
        try:
            _bg_metrics = await asyncio.to_thread(bridge.get_system_metrics)
            if tick % 120 == 0:
                asyncio.create_task(_fetch_weather())
                asyncio.create_task(_fetch_news())
            tick += 1
        except asyncio.CancelledError:
            break
        except Exception:
            pass
        await asyncio.sleep(5.0)


async def broadcast_ws(payload: Dict[str, Any]):
    dead = []
    text = json.dumps(payload, ensure_ascii=False)
    for ws in list(ws_clients):
        try:
            await ws.send_text(text)
        except Exception:
            dead.append(ws)
    for ws in dead:
        ws_clients.discard(ws)


def _schedule_broadcast(payload: Dict[str, Any]):
    if _main_loop:
        asyncio.run_coroutine_threadsafe(broadcast_ws(payload), _main_loop)


async def _handle_voice_query(session_id: str, user_text: str):
    await broadcast_ws({"event": "processing", "session_id": session_id, "user": user_text})
    try:
        rec = await agent_engine.run(user_text, source="voice", speaker_info=bridge.last_speaker_info)
        await broadcast_ws({"event": "chat", "record": rec})
        if config_store.data["interception"].get("intercept_output", True) and not rec.get("silent"):
            await bridge.speak(rec["assistant"])
        else:
            bridge._restore_volume_if_muted()
    finally:
        bridge._restore_volume_if_muted()


@app.on_event("startup")
async def on_startup():
    global _main_loop
    _main_loop = asyncio.get_running_loop()
    bridge.event_callback = lambda ev: _schedule_broadcast({"event": "log", "data": ev})
    bridge.asr_callback = lambda sid, txt: asyncio.run_coroutine_threadsafe(
        _handle_voice_query(sid, txt), _main_loop
    )
    agent_engine.on_chat_update = lambda rec: _schedule_broadcast({"event": "chat", "record": rec})
    bridge.start_listener(_main_loop)
    capclip_client.start()

    async def _on_alarm_trigger(item: Dict[str, Any]):
        kind = item.get("kind", "alarm")
        note = item.get("note", "时间到了")
        prefix = "计时结束，" if kind == "timer" else ("备忘提醒，" if kind == "reminder" else "闹钟响了，")
        await broadcast_ws({"event": "alarm_trigger", "item": item})
        await bridge.speak(f"主人，{prefix}{note}")

    alarm_manager.on_trigger = _on_alarm_trigger
    alarm_manager.start()
    global _bg_task
    _bg_task = asyncio.create_task(_background_poller())


@app.on_event("shutdown")
async def on_shutdown():
    if _bg_task:
        _bg_task.cancel()
    bridge.stop_listener()
    await capclip_client.stop()
    await alarm_manager.stop()


@app.get("/", response_class=HTMLResponse)
async def index():
    return FileResponse(BASE_DIR / "web" / "index.html", headers={"Cache-Control": "no-store"})


@app.get("/dashboard", response_class=HTMLResponse)
async def dashboard_page():
    return FileResponse(BASE_DIR / "web" / "dashboard.html", headers={"Cache-Control": "no-store"})


@app.post("/api/upload/{kind}")
async def upload_media(kind: str, request: Request, token: str = ""):
    body = await request.body()
    if kind not in ("voice", "photo") or not body:
        return JSONResponse({"ok": False}, status_code=400)
    fpath = bridge.receive_upload(token, kind, body)
    return {"ok": True, "size": len(body), "file": fpath.name}


_weather_cache: Dict[str, Any] = {"ts": 0.0, "data": None}


async def _fetch_weather() -> Dict[str, Any]:
    import time as _t
    from urllib.parse import quote
    now = _t.time()
    if _weather_cache["data"] and now - _weather_cache["ts"] < 900:
        return _weather_cache["data"]
    try:
        city_override = (config_store.data.get("device", {}).get("weather_city") or "").strip()
        city_zh = city_override
        async with httpx.AsyncClient(timeout=5.0, follow_redirects=True) as client:
            if not city_zh:
                try:
                    ip_r = await client.get("https://whois.pconline.com.cn/ipJson.jsp?json=true")
                    if ip_r.status_code == 200:
                        ip_j = json.loads(ip_r.content.decode("gbk", errors="ignore"))
                        city_zh = (ip_j.get("city") or ip_j.get("pro") or "").replace("市", "").strip()
                except Exception:
                    pass
            q_city = quote(city_zh) if city_zh else ""
            r = await client.get(f"https://wttr.in/{q_city}?format=j1&lang=zh")
            if r.status_code == 200:
                j = r.json()
                cur = j["current_condition"][0]
                day = j["weather"][0]
                area = (j.get("nearest_area") or [{}])[0]
                city_disp = city_zh or ((area.get("areaName") or [{}])[0]).get("value") or "本地"
                desc_zh = ((cur.get("lang_zh") or [{}])[0]).get("value") or ((cur.get("weatherDesc") or [{}])[0]).get("value") or ""
                code = int(cur.get("weatherCode", 113))
                ico = "☀️" if code == 113 else ("⛅" if code in (116, 119, 122) else ("🌧️" if code >= 260 else "🌤️"))
                forecast = []
                for d_item in (j.get("weather") or [])[:3]:
                    astr = (d_item.get("astronomy") or [{}])[0]
                    hourly = []
                    for h in (d_item.get("hourly") or []):
                        hr = str(int(h.get("time", "0")) // 100).zfill(2) + ":00"
                        hd = ((h.get("lang_zh") or [{}])[0]).get("value") or ((h.get("weatherDesc") or [{}])[0]).get("value") or ""
                        hourly.append({"time": hr, "temp": h.get("tempC", "--"), "desc": hd.strip()})
                    forecast.append({
                        "date": d_item.get("date", ""),
                        "min": d_item.get("mintempC", "--"),
                        "max": d_item.get("maxtempC", "--"),
                        "sunrise": astr.get("sunrise", ""),
                        "sunset": astr.get("sunset", ""),
                        "hourly": hourly,
                    })
                data = {
                    "ok": True,
                    "city": city_disp,
                    "icon": ico,
                    "temp": cur.get("temp_C", "--"),
                    "feels": cur.get("FeelsLikeC", "--"),
                    "humidity": cur.get("humidity", "--"),
                    "wind_kmph": cur.get("windspeedKmph", "--"),
                    "uv": cur.get("uvIndex", "--"),
                    "desc": desc_zh.strip(),
                    "min": day.get("mintempC", "--"),
                    "max": day.get("maxtempC", "--"),
                    "forecast": forecast,
                }
                _weather_cache["ts"] = now
                _weather_cache["data"] = data
                return data
    except Exception:
        pass
    return _weather_cache["data"] or {"ok": False, "city": "本地", "icon": "🌤️", "temp": "--", "desc": "天气获取中", "humidity": "--", "min": "--", "max": "--", "forecast": []}


_news_cache: Dict[str, Any] = {"ts": 0.0, "items": []}


async def _fetch_news() -> List[Dict[str, Any]]:
    import time as _t
    import xml.etree.ElementTree as ET
    now = _t.time()
    if _news_cache["items"] and now - _news_cache["ts"] < 900:
        return _news_cache["items"]
    feeds = [
        ("腾讯热点", "https://r.inews.qq.com/gw/event/hot_ranking_list?page_size=12"),
        ("澎湃RSS", "https://rsshub.app/thepaper/featured"),
    ]
    items: List[Dict[str, Any]] = []
    try:
        async with httpx.AsyncClient(timeout=5.0, follow_redirects=True, headers={"User-Agent": "Mozilla/5.0"}) as client:
            r = await client.get(feeds[0][1])
            if r.status_code == 200:
                jd = r.json()
                newslist = (jd.get("idlist") or [{}])[0].get("newslist") or []
                for n in newslist:
                    title = (n.get("title") or "").strip()
                    if not title or len(title) < 4 or "腾讯新闻用户最关注" in title:
                        continue
                    items.append({
                        "title": title,
                        "abstract": (n.get("abstract") or n.get("nlpAbstract") or title).strip(),
                        "source": n.get("source") or "热点新闻",
                        "time": n.get("time") or "",
                        "url": n.get("url") or "",
                    })
                    if len(items) >= 12:
                        break
    except Exception:
        pass
    if items:
        _news_cache["ts"] = now
        _news_cache["items"] = items
    return _news_cache["items"]


@app.get("/api/dashboard")
async def api_dashboard():
    # Pure in-memory instant response (< 3ms); background poller refreshes metrics/weather/news
    metrics = _bg_metrics
    weather = _weather_cache["data"] or {"ok": False, "city": "宿迁", "icon": "🌤️", "temp": "--", "desc": "加载中", "humidity": "--", "min": "--", "max": "--", "forecast": []}
    news = _news_cache["items"]
    today = datetime.now().strftime("%Y-%m-%d")
    diet = memory_store.get_diet_records(today)
    diet_kcal = round(sum(float(r.get("kcal", 0)) for r in diet), 1)
    ap = config_store.get_active_profile()
    last_chat = agent_engine.chat_log[-1] if agent_engine.chat_log else None
    recent_chats = agent_engine.chat_log[-15:]
    today_chats = sum(1 for c in agent_engine.chat_log if c.get("date", today) == today)
    vp = voiceprint_store.list_speakers()
    mem_lines = [
        ln.lstrip("- ").strip()
        for ln in (memory_store.read_user_md().splitlines() + memory_store.read_memory_md().splitlines())
        if ln.strip().startswith("-") and len(ln.strip()) > 3
    ][-6:]
    return {
        "metrics": metrics,
        "weather": weather,
        "news": news,
        "interception": config_store.data["interception"],
        "active_model": {
            "name": ap.get("name", ""),
            "model": ap.get("model", ""),
            "thinking": ap.get("thinking_mode", "off"),
        },
        "last_chat": last_chat,
        "recent_chats": recent_chats,
        "memory_notes": mem_lines,
        "today_chat_count": today_chats,
        "last_speaker": bridge.last_speaker_info,
        "voiceprints_count": len(vp.get("speakers", [])),
        "today_diet": {"kcal": diet_kcal, "count": len(diet), "latest": diet[-1] if diet else None},
        "capclip": capclip_client.get_status(),
        "alarms": alarm_manager.get_summary(),
        "lan_ip": get_local_lan_ip(bridge.target().split(":")[0]),
        "port": config_store.data["device"].get("server_port", 8765),
    }


@app.get("/api/alarms")
async def api_alarms_list():
    return {"items": alarm_manager.list_items(), "summary": alarm_manager.get_summary()}


@app.post("/api/alarms")
async def api_alarms_create(body: Dict[str, Any]):
    kind = body.get("kind", "alarm")
    if kind == "timer":
        it = alarm_manager.add_timer(int(body.get("duration_sec", 60)), body.get("note", "倒计时"))
    elif kind == "reminder":
        it = alarm_manager.add_reminder(body.get("run_at", ""), body.get("note", "备忘提醒"))
    else:
        it = alarm_manager.add_alarm(body.get("time", "08:00"), body.get("note", "闹钟提醒"), body.get("repeat", "once"))
    return {"ok": True, "item": it}


@app.post("/api/alarms/{item_id}/toggle")
async def api_alarms_toggle(item_id: str):
    it = alarm_manager.toggle_item(item_id)
    return {"ok": bool(it), "item": it}


@app.delete("/api/alarms/{item_id}")
async def api_alarms_delete(item_id: str):
    return {"ok": alarm_manager.delete_item(item_id)}


@app.get("/api/capclip")
async def api_capclip_get():
    return {
        "status": capclip_client.get_status(),
        "history": list(reversed(capclip_client.history[-30:])),
    }


@app.post("/api/capclip/config")
async def api_capclip_config(body: Dict[str, Any]):
    st = await capclip_client.update_config(body)
    return {"ok": True, "status": st}


@app.post("/api/capclip/send")
async def api_capclip_send(body: Dict[str, Any]):
    mode = body.get("mode", "text")
    if mode == "latest_photo":
        files = sorted(
            [p for p in GALLERY_DIR.iterdir() if p.is_file() and p.suffix.lower() in (".jpg", ".jpeg", ".png", ".webp")],
            key=lambda p: p.stat().st_mtime,
            reverse=True,
        )
        if not files:
            return {"ok": False, "error": "相册暂无照片可发送"}
        return await capclip_client.send_file(files[0])
    return await capclip_client.send_text(body.get("text", ""), kind=body.get("kind", "clip"))


@app.post("/api/media/control")
async def api_media_control(body: Dict[str, Any]):
    return await asyncio.to_thread(bridge.media_key, body.get("key", ""))


@app.websocket("/ws")
async def ws_endpoint(ws: WebSocket):
    await ws.accept()
    ws_clients.add(ws)
    try:
        await ws.send_text(
            json.dumps(
                {
                    "event": "init",
                    "connected": bridge.connected,
                    "config": config_store.data,
                    "chat_log": agent_engine.chat_log[-30:],
                    "logs": bridge.logs[-60:],
                    "lan_ip": get_local_lan_ip(bridge.target().split(":")[0]),
                },
                ensure_ascii=False,
            )
        )
        while True:
            await ws.receive_text()
    except WebSocketDisconnect:
        ws_clients.discard(ws)
    except Exception:
        ws_clients.discard(ws)


# ---------- REST API ----------
@app.get("/api/state")
async def get_state():
    today = datetime.now().strftime("%Y-%m-%d")
    return {
        "connected": bridge.connected,
        "lan_ip": get_local_lan_ip(bridge.target().split(":")[0]),
        "port": config_store.data["device"].get("server_port", 8765),
        "config": config_store.data,
        "chat_log": agent_engine.chat_log[-40:],
        "logs": bridge.logs[-80:],
        "tool_schemas": TOOL_SCHEMAS,
        "today_diet": memory_store.get_diet_records(today),
    }


@app.post("/api/config")
async def update_config(body: Dict[str, Any]):
    config_store.save(body)
    await broadcast_ws({"event": "config", "config": config_store.data})
    return {"ok": True, "config": config_store.data}


@app.post("/api/interception")
async def update_interception(body: Dict[str, Any]):
    inter = config_store.data["interception"]
    for k in ("intercept_input", "intercept_output", "strip_wake_words", "ignore_short_chars"):
        if k in body:
            inter[k] = body[k]
    config_store.save()
    await broadcast_ws({"event": "config", "config": config_store.data})
    return {"ok": True, "interception": inter}


@app.post("/api/chat")
async def api_chat(body: Dict[str, Any]):
    text = (body.get("text") or "").strip()
    speak_out = bool(body.get("speak", False))
    profile = body.get("profile")
    if not text:
        return JSONResponse({"ok": False, "error": "empty text"}, status_code=400)
    rec = await agent_engine.run(text, source="console", profile_override=profile)
    if speak_out:
        await bridge.speak(rec["assistant"])
    return {"ok": True, "record": rec}


@app.post("/api/chat/clear")
async def clear_chat():
    agent_engine.clear_history()
    await broadcast_ws({"event": "chat_cleared"})
    return {"ok": True}


@app.post("/api/test-model")
async def test_model(body: Dict[str, Any]):
    profile = body.get("profile") or config_store.get_active_profile()
    base_url = profile["base_url"].rstrip("/")
    headers = {"Content-Type": "application/json"}
    if profile.get("api_key"):
        headers["Authorization"] = f"Bearer {profile['api_key']}"
    try:
        async with httpx.AsyncClient(timeout=20) as client:
            r = await client.post(
                f"{base_url}/chat/completions",
                headers=headers,
                json={
                    "model": profile["model"],
                    "messages": [{"role": "user", "content": "只回复两个字：正常"}],
                    "max_tokens": 32,
                },
            )
            if r.status_code >= 400:
                return {"ok": False, "status": r.status_code, "error": r.text[:300]}
            content = r.json()["choices"][0]["message"].get("content", "")
            return {"ok": True, "reply": content}
    except Exception as e:
        return {"ok": False, "error": str(e)}


@app.get("/api/memory")
async def get_memory():
    today = datetime.now().strftime("%Y-%m-%d")
    return {
        "user_md": memory_store.read_user_md(),
        "memory_md": memory_store.read_memory_md(),
        "daily_dates": memory_store.list_daily_logs(),
        "today_daily": memory_store.read_daily_log(today),
        "diet_records": memory_store.get_diet_records(today),
    }


@app.post("/api/memory")
async def save_memory(body: Dict[str, Any]):
    if "user_md" in body:
        memory_store.write_user_md(body["user_md"])
    if "memory_md" in body:
        memory_store.write_memory_md(body["memory_md"])
    return {"ok": True}


@app.get("/api/memory/daily/{date_str}")
async def get_daily(date_str: str):
    return {"date": date_str, "content": memory_store.read_daily_log(date_str)}


@app.delete("/api/diet/{rec_id}")
async def del_diet(rec_id: int):
    return {"ok": memory_store.delete_diet_record(rec_id)}


@app.post("/api/speak")
async def api_speak(body: Dict[str, Any]):
    text = (body.get("text") or "").strip()
    return await bridge.speak(text)


@app.get("/api/gallery")
async def get_gallery():
    files = sorted(
        [p for p in MEDIA_DIR.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png")],
        key=lambda p: p.stat().st_mtime,
        reverse=True,
    )
    items = [
        {
            "name": p.name,
            "kind": "photo" if p.name.startswith("photo_") else "screen",
            "url": f"/media/files/{p.name}",
            "size_kb": round(p.stat().st_size / 1024, 1),
            "ts": datetime.fromtimestamp(p.stat().st_mtime).strftime("%m-%d %H:%M:%S"),
        }
        for p in files[:40]
    ]
    return {"items": items}


@app.delete("/api/gallery/{filename}")
async def delete_gallery_item(filename: str):
    if "/" in filename or "\\" in filename or ".." in filename:
        return JSONResponse({"ok": False}, status_code=400)
    p = MEDIA_DIR / filename
    if p.exists():
        p.unlink()
        return {"ok": True}
    return {"ok": False}


@app.post("/api/speaker/control")
async def api_control(body: Dict[str, Any]):
    action = body.get("action", "")
    value = str(body.get("value", ""))
    if action == "screenshot":
        return await asyncio.to_thread(bridge.capture_screen)
    if action == "photo":
        return await asyncio.to_thread(bridge.take_photo)
    if action == "get_volume":
        return {"ok": True, "volume": await asyncio.to_thread(bridge.get_volume)}
    if action == "speak":
        asyncio.create_task(bridge.speak(value))
        return {"ok": True, "action": "speak"}
    return await asyncio.to_thread(bridge.control, action, value)


@app.get("/api/voiceprints")
async def get_voiceprints():
    return voiceprint_store.list_speakers()


@app.post("/api/voiceprints/settings")
async def set_voiceprint_settings(body: Dict[str, Any]):
    voiceprint_store.set_settings(body.get("enabled"), body.get("threshold"))
    return {"ok": True, **voiceprint_store.list_speakers()}


@app.post("/api/voiceprints/enroll")
async def enroll_voiceprint(body: Dict[str, Any]):
    name = (body.get("name") or "").strip()
    role = (body.get("role") or name).strip()
    if not name:
        return JSONResponse({"ok": False, "error": "请输入说话人姓名"}, status_code=400)
    wav = await asyncio.to_thread(bridge.record_voice_sample, 3500)
    if not wav:
        return {"ok": False, "error": "音箱录音失败（请确认已授予麦克风权限且音箱在线）"}
    res = voiceprint_store.enroll_from_wav(name, role, wav)
    if res.get("ok"):
        await bridge.speak(f"这段声音已收到，已录入{name}的第{res['samples']}段声纹。")
    return res


@app.post("/api/voiceprints/identify")
async def identify_voiceprint():
    wav = await asyncio.to_thread(bridge.record_voice_sample, 3000)
    if not wav:
        return {"ok": False, "error": "音箱录音失败"}
    res = voiceprint_store.identify_from_wav(wav)
    if res.get("matched"):
        await bridge.speak(f"听出来了，你是{res['speaker']}！")
    else:
        await bridge.speak("暂时没认出你的声音，可以先录入几段声纹哦。")
    return {"ok": True, **res}


@app.delete("/api/voiceprints/{sid}")
async def delete_voiceprint(sid: str):
    return {"ok": voiceprint_store.delete_speaker(sid)}


# ---------- Standard MCP JSON-RPC Endpoint (/mcp) ----------
MCP_TOOLS = [
    {
        "name": "genie_speak",
        "description": "让天猫精灵音箱直接念出一段中文或英文语音。",
        "inputSchema": {
            "type": "object",
            "properties": {"text": {"type": "string", "description": "要朗读的文本"}},
            "required": ["text"],
        },
    },
    {
        "name": "genie_ask",
        "description": "向天猫精灵 AI Agent 发送指令或问题，并可选择是否让音箱朗读回复。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "prompt": {"type": "string"},
                "speak": {"type": "boolean", "default": True},
            },
            "required": ["prompt"],
        },
    },
    {
        "name": "genie_screenshot",
        "description": "截取天猫精灵当前屏幕画面，返回本地绝对路径与访问 URL。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "genie_take_photo",
        "description": "使用天猫精灵前置摄像头拍照，返回照片路径。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "genie_control",
        "description": "控制天猫精灵音箱（volume/netease/home/stock_home/settings/stop_audio/open_package/reboot）。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "action": {"type": "string"},
                "value": {"type": "string", "default": ""},
            },
            "required": ["action"],
        },
    },
    {
        "name": "genie_memory_read",
        "description": "读取天猫精灵长期记忆（USER.md / MEMORY.md / 今日饮食）。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "genie_memory_write",
        "description": "向 USER.md 或 MEMORY.md 追加一条长期记忆。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "target": {"type": "string", "enum": ["USER.md", "MEMORY.md"]},
                "content": {"type": "string"},
            },
            "required": ["target", "content"],
        },
    },
    {
        "name": "genie_set_intercept",
        "description": "开关天猫精灵的语音输入拦截和原厂输出拦截。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "intercept_input": {"type": "boolean"},
                "intercept_output": {"type": "boolean"},
            },
        },
    },
]


@app.post("/mcp")
async def mcp_endpoint(request: Request):
    req = await request.json()
    rpc_id = req.get("id")
    method = req.get("method", "")
    params = req.get("params") or {}

    if method == "initialize":
        result = {
            "protocolVersion": "2024-11-05",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "tmall-genie-mcp", "version": "1.0.0"},
        }
    elif method == "notifications/initialized":
        return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {}})
    elif method == "tools/list":
        result = {"tools": MCP_TOOLS}
    elif method == "tools/call":
        name = params.get("name", "")
        args = params.get("arguments") or {}
        if name == "genie_speak":
            out = await bridge.speak(args.get("text", ""))
        elif name == "genie_ask":
            rec = await agent_engine.run(args.get("prompt", ""), source="mcp")
            if args.get("speak", True):
                await bridge.speak(rec["assistant"])
            out = rec
        elif name == "genie_screenshot":
            out = await asyncio.to_thread(bridge.capture_screen)
        elif name == "genie_take_photo":
            out = await asyncio.to_thread(bridge.take_photo)
        elif name == "genie_control":
            out = await asyncio.to_thread(bridge.control, args.get("action", ""), str(args.get("value", "")))
        elif name == "genie_memory_read":
            out = {
                "user_md": memory_store.read_user_md(),
                "memory_md": memory_store.read_memory_md(),
                "today_diet": memory_store.get_diet_records(datetime.now().strftime("%Y-%m-%d")),
            }
        elif name == "genie_memory_write":
            out = {"ok": True, "message": memory_store.append_memory(args.get("target", "USER.md"), args.get("content", ""))}
        elif name == "genie_set_intercept":
            inter = config_store.data["interception"]
            if "intercept_input" in args:
                inter["intercept_input"] = bool(args["intercept_input"])
            if "intercept_output" in args:
                inter["intercept_output"] = bool(args["intercept_output"])
            config_store.save()
            await broadcast_ws({"event": "config", "config": config_store.data})
            out = {"ok": True, "interception": inter}
        else:
            out = {"ok": False, "error": f"Unknown MCP tool: {name}"}

        result = {
            "content": [{"type": "text", "text": json.dumps(out, ensure_ascii=False, indent=2)}]
        }
    else:
        return JSONResponse(
            {"jsonrpc": "2.0", "id": rpc_id, "error": {"code": -32601, "message": f"Method not found: {method}"}}
        )

    return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": result})


if __name__ == "__main__":
    import uvicorn

    port = int(config_store.data["device"].get("server_port", 8765))
    uvicorn.run("server:app", host="0.0.0.0", port=port, reload=False)
