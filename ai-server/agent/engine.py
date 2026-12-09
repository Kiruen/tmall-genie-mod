import json
import re
import time
from datetime import datetime
from typing import Any, Callable, Dict, List, Optional

import httpx

from agent.config import config_store
from agent.fastpath import try_fastpath
from agent.memory import memory_store
from agent.tools import execute_tool, get_enabled_tool_schemas

_TOOL_HINT_KEYWORDS = (
    "记住", "记一下", "忘了", "喜好", "我叫", "名字", "记忆",
    "吃了", "早餐", "午餐", "晚餐", "加餐", "热量", "卡路里", "千卡", "饮食",
    "几点", "星期", "日期", "今天",
    "搜索", "搜一下", "查一下", "最新", "新闻", "股价", "天气", "网页", "http",
    "截屏", "截图", "屏幕", "拍照", "照片", "看看", "眼前", "面前",
    "音量", "声音", "打开", "网易云", "桌面", "设置", "停止", "暂停", "播放",
    "闹钟", "提醒", "备忘", "计时", "倒计时", "叫我", "分钟后", "小时后",
    "上午", "下午", "晚上", "明早", "明天", "后天", "点半", "点钟", "点要",
)


def _build_payload(
    profile: Dict[str, Any],
    messages: List[Dict[str, Any]],
    tools: List[Dict[str, Any]],
) -> Dict[str, Any]:
    payload: Dict[str, Any] = {
        "model": profile["model"],
        "messages": messages,
        "temperature": float(profile.get("temperature", 0.7)),
        "top_p": float(profile.get("top_p", 0.95)),
        "max_tokens": int(profile.get("max_tokens", 1024)),
    }

    pp = float(profile.get("presence_penalty", 0.0))
    fp = float(profile.get("frequency_penalty", 0.0))
    if pp != 0.0:
        payload["presence_penalty"] = pp
    if fp != 0.0:
        payload["frequency_penalty"] = fp

    if tools:
        payload["tools"] = tools
        payload["tool_choice"] = "auto"

    # Provider-specific thinking control
    ptype = (profile.get("provider_type") or "custom").lower()
    tmode = (profile.get("thinking_mode") or "off").lower()
    effort = (profile.get("reasoning_effort") or "medium").lower()

    if tmode in ("on", "off"):
        enabled = tmode == "on"
        if ptype == "doubao":
            payload["thinking"] = {"type": "enabled" if enabled else "disabled"}
        elif ptype == "ollama":
            payload["think"] = enabled
        elif ptype == "openai":
            if enabled:
                payload["reasoning_effort"] = effort if effort != "none" else "low"
                # Reasoning models on OpenAI often reject temperature/top_p if reasoning_effort is set
            elif effort == "none":
                payload["reasoning_effort"] = "none"
        elif ptype == "deepseek":
            if "reasoner" not in profile["model"].lower():
                payload["thinking"] = {"type": "enabled" if enabled else "disabled"}
        else:
            payload["enable_thinking"] = enabled

    extra = profile.get("extra_body")
    if isinstance(extra, dict) and extra:
        payload.update(extra)

    return payload


def _extract_thinking(content: str, reasoning_field: Optional[str]) -> tuple[str, str]:
    thinking = (reasoning_field or "").strip()
    clean = content or ""
    m = re.search(r"<think>(.*?)</think>", clean, flags=re.S | re.I)
    if m:
        if not thinking:
            thinking = m.group(1).strip()
        clean = re.sub(r"<think>.*?</think>", "", clean, flags=re.S | re.I).strip()
    return clean, thinking


class AgentEngine:
    def __init__(self):
        self.chat_log: List[Dict[str, Any]] = memory_store.load_recent_chat_history(100)
        self.history: List[Dict[str, Any]] = []
        for rec in self.chat_log[-20:]:
            if rec.get("user") and rec.get("assistant"):
                self.history.append({"role": "user", "content": rec["user"]})
                self.history.append({"role": "assistant", "content": rec["assistant"]})
        self.on_chat_update: Optional[Callable[[Dict[str, Any]], None]] = None

    def clear_history(self):
        self.history.clear()
        self.chat_log.clear()

    async def run(
        self,
        user_text: str,
        source: str = "voice",
        profile_override: Optional[str] = None,
        speaker_info: Optional[Dict[str, Any]] = None,
    ) -> Dict[str, Any]:
        t0 = time.time()

        # 1ms local Fast-Path for high-frequency device/time/media commands
        fast = try_fastpath(user_text)
        if fast is not None:
            latency_ms = int((time.time() - t0) * 1000)
            speaker_name = (speaker_info or {}).get("speaker", "") if (speaker_info and speaker_info.get("matched")) else ""
            record = {
                "id": int(time.time() * 1000),
                "ts": datetime.now().strftime("%H:%M:%S"),
                "source": source,
                "speaker": speaker_name,
                "model": "⚡ Fast-Path (本地直达)",
                "user": user_text,
                "assistant": fast["reply"],
                "thinking": "",
                "tools": [{"step": 1, "name": fast["tool"], "args": {}, "result": {"ok": True}}],
                "media": [],
                "latency_ms": latency_ms,
                "silent": bool(fast.get("silent", False)),
            }
            memory_store.append_daily_log(user_text, fast["reply"], record=record)
            self.chat_log.append(record)
            if self.on_chat_update:
                self.on_chat_update(record)
            return record

        if profile_override and profile_override in config_store.data["profiles"]:
            profile = config_store.data["profiles"][profile_override]
        else:
            profile = config_store.get_active_profile()

        max_turns = int(profile.get("max_history_turns", 12))
        max_steps = int(profile.get("max_agent_steps", 6))
        supports_vision = bool(profile.get("supports_vision", False))
        # Smart on-demand tool loading: skip 10 verbose tool schemas for pure chat/math to make local 9B models 3x faster
        all_enabled_tools = get_enabled_tool_schemas()
        needs_tools = any(k in user_text for k in _TOOL_HINT_KEYWORDS)
        tools = all_enabled_tools if needs_tools else []

        sys_prompt = (
            profile.get("system_prompt", "").strip()
            + "\n\n"
            + memory_store.build_memory_prompt()
        )

        speaker_prefix = ""
        speaker_name = ""
        if speaker_info and speaker_info.get("matched"):
            speaker_name = speaker_info.get("speaker", "")
            role = speaker_info.get("role", speaker_name)
            score = int(round(float(speaker_info.get("score", 0)) * 100))
            speaker_prefix = f"[声纹识别当前说话人：{speaker_name}（称呼：{role}，置信度 {score}%）]\n"

        messages: List[Dict[str, Any]] = [{"role": "system", "content": sys_prompt}]
        messages.extend(self.history[-(max_turns * 2) :])
        messages.append({"role": "user", "content": speaker_prefix + user_text})

        tool_trace: List[Dict[str, Any]] = []
        collected_thinking: List[str] = []
        attached_media: List[str] = []
        final_answer = ""

        base_url = profile["base_url"].rstrip("/")
        api_key = profile.get("api_key", "").strip()
        headers = {"Content-Type": "application/json"}
        if api_key:
            headers["Authorization"] = f"Bearer {api_key}"

        async with httpx.AsyncClient(timeout=float(profile.get("timeout", 60))) as client:
            is_ollama = (profile.get("provider_type") or "").lower() == "ollama"
            ollama_base = re.sub(r"/v1/?$", "", base_url)
            tmode = (profile.get("thinking_mode") or "off").lower()

            for step in range(max_steps):
                if is_ollama:
                    # Use Ollama native /api/chat so think: false is strictly honored
                    ollama_msgs = []
                    for m in messages:
                        role = m.get("role")
                        if role == "tool":
                            ollama_msgs.append({"role": "tool", "content": m.get("content") or ""})
                        elif isinstance(m.get("content"), list):
                            txt_parts = [p.get("text", "") for p in m["content"] if p.get("type") == "text"]
                            imgs = [
                                p["image_url"]["url"].split(",", 1)[-1]
                                for p in m["content"]
                                if p.get("type") == "image_url" and "," in p.get("image_url", {}).get("url", "")
                            ]
                            entry: Dict[str, Any] = {"role": role, "content": "\n".join(txt_parts)}
                            if imgs:
                                entry["images"] = imgs
                            ollama_msgs.append(entry)
                        else:
                            entry = {"role": role, "content": m.get("content") or ""}
                            if m.get("tool_calls"):
                                entry["tool_calls"] = [
                                    {
                                        "function": {
                                            "name": tc["function"]["name"],
                                            "arguments": json.loads(tc["function"]["arguments"])
                                            if isinstance(tc["function"].get("arguments"), str)
                                            else (tc["function"].get("arguments") or {}),
                                        }
                                    }
                                    for tc in m["tool_calls"]
                                ]
                            ollama_msgs.append(entry)

                    o_payload: Dict[str, Any] = {
                        "model": profile["model"],
                        "messages": ollama_msgs,
                        "stream": False,
                        "keep_alive": "30m",
                        "options": {
                            "temperature": float(profile.get("temperature", 0.7)),
                            "top_p": float(profile.get("top_p", 0.95)),
                            "num_predict": int(profile.get("max_tokens", 1024)),
                        },
                    }
                    if tmode in ("on", "off"):
                        o_payload["think"] = tmode == "on"
                    if tools:
                        o_payload["tools"] = tools
                    extra = profile.get("extra_body")
                    if isinstance(extra, dict) and extra:
                        o_payload.update(extra)

                    resp = await client.post(f"{ollama_base}/api/chat", json=o_payload)
                    if resp.status_code >= 400:
                        final_answer = f"Ollama 请求失败 ({resp.status_code}): {resp.text[:300]}"
                        break
                    odata = resp.json()
                    omsg = odata.get("message") or {}
                    raw_content = omsg.get("content") or ""
                    reasoning_field = omsg.get("thinking") or ""
                    clean_content, step_think = _extract_thinking(raw_content, reasoning_field)
                    if step_think and tmode != "off":
                        collected_thinking.append(step_think)

                    raw_tcs = omsg.get("tool_calls") or []
                    tool_calls = []
                    for idx, tc in enumerate(raw_tcs):
                        fn = tc.get("function") or {}
                        args_val = fn.get("arguments")
                        args_str = args_val if isinstance(args_val, str) else json.dumps(args_val or {}, ensure_ascii=False)
                        tool_calls.append(
                            {
                                "id": f"call_{step}_{idx}",
                                "type": "function",
                                "function": {"name": fn.get("name", ""), "arguments": args_str},
                            }
                        )
                else:
                    payload = _build_payload(profile, messages, tools)
                    resp = await client.post(
                        f"{base_url}/chat/completions",
                        headers=headers,
                        json=payload,
                    )
                    if resp.status_code >= 400:
                        err_text = resp.text[:400]
                        final_answer = f"模型请求失败 ({resp.status_code}): {err_text}"
                        break

                    data = resp.json()
                    choice = data["choices"][0]
                    msg = choice["message"]
                    raw_content = msg.get("content") or ""
                    reasoning_field = msg.get("reasoning_content") or msg.get("reasoning")
                    clean_content, step_think = _extract_thinking(raw_content, reasoning_field)
                    if step_think:
                        collected_thinking.append(step_think)
                    tool_calls = msg.get("tool_calls") or []

                if not tool_calls:
                    final_answer = clean_content or (step_think.splitlines()[-1] if step_think else "好的，已经帮你处理好了。")
                    break

                messages.append(
                    {
                        "role": "assistant",
                        "content": clean_content or "",
                        "tool_calls": tool_calls,
                    }
                )
                pending_images: List[str] = []

                for tc in tool_calls:
                    fn_name = tc["function"]["name"]
                    try:
                        fn_args = json.loads(tc["function"].get("arguments") or "{}")
                    except Exception:
                        fn_args = {}

                    res_obj, img_data_url = await execute_tool(fn_name, fn_args)
                    if res_obj.get("url") and str(res_obj["url"]).startswith("/media/"):
                        attached_media.append(res_obj["url"])
                    if img_data_url and supports_vision:
                        pending_images.append(img_data_url)

                    tool_trace.append(
                        {
                            "step": step + 1,
                            "name": fn_name,
                            "args": fn_args,
                            "result": res_obj,
                        }
                    )
                    messages.append(
                        {
                            "role": "tool",
                            "tool_call_id": tc["id"],
                            "content": json.dumps(res_obj, ensure_ascii=False),
                        }
                    )

                if pending_images:
                    content_parts: List[Dict[str, Any]] = [
                        {"type": "text", "text": "这是刚通过音箱工具采集到的画面，请结合画面回答用户。"}
                    ]
                    for img in pending_images:
                        content_parts.append({"type": "image_url", "image_url": {"url": img}})
                    messages.append({"role": "user", "content": content_parts})
            else:
                final_answer = "工具调用步数已达上限，请简化问题重试。"

        latency_ms = int((time.time() - t0) * 1000)
        self.history.append({"role": "user", "content": user_text})
        self.history.append({"role": "assistant", "content": final_answer})
        if len(self.history) > max_turns * 4:
            self.history = self.history[-(max_turns * 2) :]

        record = {
            "id": int(time.time() * 1000),
            "ts": datetime.now().strftime("%H:%M:%S"),
            "source": source,
            "speaker": speaker_name,
            "model": f"{profile.get('name', '')} · {profile['model']}",
            "user": user_text,
            "assistant": final_answer,
            "thinking": "\n\n".join(collected_thinking),
            "tools": tool_trace,
            "media": attached_media,
            "latency_ms": latency_ms,
        }
        memory_store.append_daily_log(user_text, final_answer, record=record)
        self.chat_log.append(record)
        if len(self.chat_log) > 100:
            self.chat_log = self.chat_log[-100:]
        if self.on_chat_update:
            self.on_chat_update(record)
        return record


agent_engine = AgentEngine()
