import re
from datetime import datetime
from typing import Any, Dict, Optional

from bridge.adb_bridge import bridge


def _cn_or_digit_to_int(s: str) -> Optional[int]:
    m = re.search(r"(\d+)", s)
    if m:
        return int(m.group(1))
    cn_map = {"零": 0, "十": 10, "二十": 20, "三十": 30, "四十": 40, "五十": 50,
              "六十": 60, "七十": 70, "八十": 80, "九十": 90, "一百": 100}
    for k, v in cn_map.items():
        if k in s:
            return v
    return None


def try_fastpath(text: str) -> Optional[Dict[str, Any]]:
    """Sub-10ms local intent router for high-frequency speaker commands."""
    t = text.strip().rstrip("。！？!? ")
    if not t or len(t) > 18:
        return None

    # 1. Volume commands (fast direct LAN HTTP, avoids double-execution jitter)
    if any(k in t for k in ("音量", "声音")):
        if any(k in t for k in ("静音", "闭嘴", "关掉声音")):
            bridge.set_volume(0)
            return {"tool": "fast_volume", "reply": "已静音。", "silent": True}
        if any(k in t for k in ("大一点", "大点", "调大", "提高", "大声", "加")):
            cur = bridge.get_volume()
            nv = bridge.set_volume(min(100, cur + 15))
            return {"tool": "fast_volume", "reply": f"音量已调到{nv}。"}
        if any(k in t for k in ("小一点", "小点", "调小", "降低", "小声", "减")):
            cur = bridge.get_volume()
            nv = bridge.set_volume(max(10, cur - 15))
            return {"tool": "fast_volume", "reply": f"音量已调到{nv}。"}
        val = _cn_or_digit_to_int(t)
        if val is not None:
            # Handle 0..10 scale spoken as 1..10 vs 0..100
            target = val * 10 if (1 <= val <= 10 and "百分之" not in t) else val
            nv = bridge.set_volume(target)
            return {"tool": "fast_volume", "reply": f"好的，音量已设为{nv}。"}

    # 2. Time / Date
    if re.search(r"^(现在)?几点(了)?$|^现在什么时间$", t):
        now = datetime.now()
        return {"tool": "fast_time", "reply": f"现在是{now.hour}点{now.minute:02d}分。"}
    if re.search(r"^今天(几号|星期几|周几|是什么日子)$", t):
        days = ["星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"]
        now = datetime.now()
        return {"tool": "fast_time", "reply": f"今天是{now.month}月{now.day}日，{days[now.weekday()]}。"}

    # 3. Media playback controls
    if t in ("下一首", "下一曲", "切歌", "换一首歌"):
        bridge.media_key("next")
        return {"tool": "fast_media", "reply": "好的，下一首。", "silent": True}
    if t in ("上一首", "上一曲"):
        bridge.media_key("prev")
        return {"tool": "fast_media", "reply": "好的，上一首。", "silent": True}
    if t in ("暂停", "暂停播放", "停止播放", "别放了", "停一下"):
        bridge.media_key("pause")
        return {"tool": "fast_media", "reply": "已暂停。", "silent": True}
    if t in ("播放", "开始播放", "播放开始", "继续播放", "恢复播放", "继续听", "继续", "播放音乐", "继续放歌"):
        bridge.media_key("play")
        return {"tool": "fast_media", "reply": "继续播放。", "silent": True}

    # 4. App / Home shortcuts
    if any(k in t for k in ("打开网易云", "网易云音乐")):
        bridge.control("netease")
        return {"tool": "fast_app", "reply": "已为你打开网易云音乐。"}
    if any(k in t for k in ("打开洛雪", "洛雪音乐")):
        bridge.control("open_package", "cn.toside.music.mobile")
        return {"tool": "fast_app", "reply": "已为你打开洛雪音乐。"}
    if any(k in t for k in ("打开b站", "打开B站", "打开哔哩哔哩", "看b站", "看B站")):
        bridge.control("open_package", "com.xx.blbl")
        return {"tool": "fast_app", "reply": "已为你打开B站。"}
    if any(k in t.lower() for k in ("youtube", "油管")):
        bridge.control("open_package", "org.smarttube.stable")
        return {"tool": "fast_app", "reply": "已为你打开YouTube。"}
    if "clash" in t.lower() or "代理" in t or "梯子" in t:
        bridge.control("open_package", "com.github.metacubex.clash.meta")
        return {"tool": "fast_app", "reply": "已打开Clash。"}
    if any(k in t for k in ("回到桌面", "返回桌面", "回首页", "打开时钟")):
        bridge.control("home")
        return {"tool": "fast_app", "reply": "已回到桌面。"}
    if "打开抖音" in t:
        bridge.control("open_package", "com.ss.android.ugc.aweme")
        return {"tool": "fast_app", "reply": "已打开抖音。"}
    if "打开设置" in t:
        bridge.control("settings")
        return {"tool": "fast_app", "reply": "已打开系统设置。"}

    return None
