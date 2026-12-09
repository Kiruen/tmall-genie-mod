import asyncio
import base64
import html
import re
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List, Tuple

import httpx

from agent.alarms import alarm_manager
from agent.config import config_store
from agent.memory import memory_store
from bridge.adb_bridge import bridge


TOOL_SCHEMAS: List[Dict[str, Any]] = [
    {
        "type": "function",
        "function": {
            "name": "save_user_memory",
            "description": "将用户的个人信息、喜好、习惯、称呼或重要长期备忘写入 USER.md 或 MEMORY.md。",
            "parameters": {
                "type": "object",
                "properties": {
                    "target": {
                        "type": "string",
                        "enum": ["USER.md", "MEMORY.md"],
                        "description": "USER.md 存放用户称呼、喜好、个人信息；MEMORY.md 存放长期备忘与事实。",
                    },
                    "content": {"type": "string", "description": "要记住的简洁内容"},
                },
                "required": ["target", "content"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "read_memory",
            "description": "读取 USER.md、MEMORY.md 或指定日期的对话日志。",
            "parameters": {
                "type": "object",
                "properties": {
                    "target": {
                        "type": "string",
                        "description": "USER.md、MEMORY.md 或日期如 2026-12-09",
                    }
                },
                "required": ["target"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "record_diet",
            "description": "记录用户的一餐饮食和估算热量（千卡），返回今日累计热量。",
            "parameters": {
                "type": "object",
                "properties": {
                    "meal": {"type": "string", "description": "餐次，如 早餐/午餐/晚餐/加餐"},
                    "items": {"type": "string", "description": "食物与克重明细，如 糙米饭100g、黄瓜50g"},
                    "total_kcal": {"type": "number", "description": "本餐估算总热量（千卡）"},
                },
                "required": ["meal", "items", "total_kcal"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "get_diet_summary",
            "description": "查询指定日期（默认今天）的饮食记录和总热量。",
            "parameters": {
                "type": "object",
                "properties": {
                    "date": {"type": "string", "description": "日期 YYYY-MM-DD，留空默认今天"}
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "get_current_time",
            "description": "获取当前准确的日期、时间和星期。",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "web_search",
            "description": "联网搜索实时信息（天气、新闻、百科、价格、食谱、热量等）。",
            "parameters": {
                "type": "object",
                "properties": {
                    "query": {"type": "string", "description": "搜索关键词"}
                },
                "required": ["query"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "fetch_webpage",
            "description": "抓取指定网页的纯文本正文内容。",
            "parameters": {
                "type": "object",
                "properties": {
                    "url": {"type": "string", "description": "要读取的网页 URL"}
                },
                "required": ["url"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "capture_speaker_screen",
            "description": "截取天猫精灵当前屏幕画面，可用于查看屏幕上正在显示什么。",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "take_camera_photo",
            "description": "调用天猫精灵前置摄像头拍一张照片，查看音箱眼前看到了什么。",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "control_speaker",
            "description": "控制天猫精灵音箱（调音量、打开网易云音乐、回极简桌面、回原厂桌面、打开设置、停止播报等）。",
            "parameters": {
                "type": "object",
                "properties": {
                    "action": {
                        "type": "string",
                        "enum": ["volume", "netease", "home", "stock_home", "settings", "stop_audio", "open_package"],
                        "description": "控制动作",
                    },
                    "value": {"type": "string", "description": "可选参数，如音量 0-15 或包名"},
                },
                "required": ["action"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "manage_alarm_timer",
            "description": "管理音箱的闹钟、备忘提醒与倒计时（支持添加/查询/开关/删除，到点自动语音播报备忘内容）。",
            "parameters": {
                "type": "object",
                "properties": {
                    "action": {
                        "type": "string",
                        "enum": ["add_alarm", "add_reminder", "add_timer", "list", "delete", "toggle", "clear_timers"],
                        "description": "操作类型",
                    },
                    "time": {"type": "string", "description": "闹钟时间 HH:MM 或提醒时间 YYYY-MM-DD HH:MM"},
                    "duration_sec": {"type": "integer", "description": "倒计时秒数（如 5分钟=300）"},
                    "note": {"type": "string", "description": "备忘/提醒内容（到点会语音播报）"},
                    "repeat": {"type": "string", "enum": ["once", "daily", "weekdays"], "description": "闹钟重复规则"},
                    "id": {"type": "string", "description": "要删除或开关的条目ID"},
                },
                "required": ["action"],
            },
        },
    },
]


def get_enabled_tool_schemas() -> List[Dict[str, Any]]:
    enabled = config_store.data.get("tools_enabled", {})
    return [t for t in TOOL_SCHEMAS if enabled.get(t["function"]["name"], True)]


def _strip_html(raw: str) -> str:
    txt = re.sub(r"<(script|style)[^>]*>.*?</\1>", " ", raw, flags=re.S | re.I)
    txt = re.sub(r"<[^>]+>", " ", txt)
    txt = html.unescape(txt)
    txt = re.sub(r"\s+", " ", txt).strip()
    return txt


async def _web_search(query: str) -> str:
    try:
        async with httpx.AsyncClient(timeout=12, follow_redirects=True) as client:
            r = await client.get(
                "https://lite.duckduckgo.com/lite/",
                params={"q": query},
                headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"},
            )
            text = _strip_html(r.text)
            return text[:2500] if text else "未找到相关结果"
    except Exception as e:
        return f"搜索失败: {e}"


async def _fetch_webpage(url: str) -> str:
    try:
        async with httpx.AsyncClient(timeout=15, follow_redirects=True) as client:
            r = await client.get(url, headers={"User-Agent": "Mozilla/5.0"})
            text = _strip_html(r.text)
            return text[:3500] if text else "网页内容为空"
    except Exception as e:
        return f"抓取网页失败: {e}"


def _encode_image_data_url(path_str: str) -> str:
    p = Path(path_str)
    if not p.exists():
        return ""
    mime = "image/png" if p.suffix.lower() == ".png" else "image/jpeg"
    b64 = base64.b64encode(p.read_bytes()).decode("ascii")
    return f"data:{mime};base64,{b64}"


async def execute_tool(name: str, args: Dict[str, Any]) -> Tuple[Dict[str, Any], str]:
    """Execute a tool and return (json_result, optional_image_data_url)."""
    if name == "save_user_memory":
        msg = memory_store.append_memory(args.get("target", "USER.md"), args.get("content", ""))
        return {"ok": True, "message": msg}, ""

    if name == "read_memory":
        target = args.get("target", "USER.md")
        if target.lower() == "user.md":
            return {"ok": True, "content": memory_store.read_user_md()}, ""
        if target.lower() == "memory.md":
            return {"ok": True, "content": memory_store.read_memory_md()}, ""
        return {"ok": True, "content": memory_store.read_daily_log(target)}, ""

    if name == "record_diet":
        res = memory_store.record_diet(
            args.get("meal", "加餐"),
            args.get("items", ""),
            float(args.get("total_kcal", 0)),
        )
        return {"ok": True, **res}, ""

    if name == "get_diet_summary":
        date_str = args.get("date") or datetime.now().strftime("%Y-%m-%d")
        recs = memory_store.get_diet_records(date_str)
        total = round(sum(r["kcal"] for r in recs), 1)
        return {"ok": True, "date": date_str, "total_kcal": total, "records": recs}, ""

    if name == "get_current_time":
        now = datetime.now()
        return {
            "ok": True,
            "datetime": now.strftime("%Y-%m-%d %H:%M:%S"),
            "weekday": now.strftime("%A"),
        }, ""

    if name == "web_search":
        res_text = await _web_search(args.get("query", ""))
        return {"ok": True, "summary": res_text}, ""

    if name == "fetch_webpage":
        res_text = await _fetch_webpage(args.get("url", ""))
        return {"ok": True, "content": res_text}, ""

    if name == "capture_speaker_screen":
        res = await asyncio.to_thread(bridge.capture_screen)
        img_url = _encode_image_data_url(res["path"]) if res.get("ok") else ""
        return res, img_url

    if name == "take_camera_photo":
        res = await asyncio.to_thread(bridge.take_photo)
        img_url = _encode_image_data_url(res["path"]) if res.get("ok") else ""
        return res, img_url

    if name == "control_speaker":
        res = await asyncio.to_thread(bridge.control, args.get("action", ""), args.get("value", ""))
        return res, ""

    if name == "manage_alarm_timer":
        act = args.get("action", "list")
        if act == "add_alarm":
            it = alarm_manager.add_alarm(args.get("time", "08:00"), args.get("note", "闹钟提醒"), args.get("repeat", "once"))
            return {"ok": True, "item": it}, ""
        if act == "add_reminder":
            it = alarm_manager.add_reminder(args.get("time", ""), args.get("note", "备忘提醒"))
            return {"ok": True, "item": it}, ""
        if act == "add_timer":
            it = alarm_manager.add_timer(int(args.get("duration_sec", 60)), args.get("note", "倒计时"))
            return {"ok": True, "item": it}, ""
        if act == "delete":
            return {"ok": alarm_manager.delete_item(args.get("id", ""))}, ""
        if act == "toggle":
            it = alarm_manager.toggle_item(args.get("id", ""))
            return {"ok": bool(it), "item": it}, ""
        if act == "clear_timers":
            return {"ok": True, "removed": alarm_manager.clear_kind("timer")}, ""
        return {"ok": True, "items": alarm_manager.list_items()}, ""

    return {"ok": False, "error": f"Unknown tool: {name}"}, ""
