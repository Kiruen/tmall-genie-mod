import json
import os
from pathlib import Path
from typing import Any, Dict, List, Optional

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"
CONFIG_FILE = DATA_DIR / "config.json"


DEFAULT_CONFIG: Dict[str, Any] = {
    "device": {
        "adb_target": "192.168.0.135:5555",
        "server_port": 8765,
        "local_ip_override": "",
    },
    "interception": {
        "intercept_input": True,
        "intercept_output": True,
        "strip_wake_words": ["天猫精灵", "精灵精灵"],
        "ignore_short_chars": 1,
        "debounce_seconds": 1.2,
    },
    "tts": {
        "engine": "edge",
        "voice": "zh-CN-XiaoxiaoNeural",
        "rate": "+5%",
        "volume": "+0%",
        "pitch": "+0Hz",
        "play_on_speaker": True,
    },
    "active_profile": "deepseek",
    "profiles": {
        "deepseek": {
            "name": "DeepSeek",
            "provider_type": "deepseek",
            "base_url": "https://api.deepseek.com/v1",
            "api_key": "",
            "model": "deepseek-chat",
            "system_prompt": (
                "你是运行在用户桌面天猫精灵上的智能语音助手。回答请简洁自然、口语化，适合语音朗读（避免过多 Markdown 符号）。"
                "当用户提到个人信息、喜好或让你记住某些事时，主动调用 save_user_memory 工具记录到 USER.md 或 MEMORY.md。"
                "当用户提到吃了什么或询问热量时，主动调用 record_diet 工具记录并计算热量。"
                "需要查实时信息、控制音箱、截屏或拍照时，主动调用对应工具。"
            ),
            "thinking_mode": "off",
            "reasoning_effort": "medium",
            "temperature": 0.7,
            "top_p": 0.95,
            "max_tokens": 1024,
            "presence_penalty": 0.0,
            "frequency_penalty": 0.0,
            "timeout": 60,
            "max_history_turns": 12,
            "max_agent_steps": 6,
            "supports_vision": False,
            "extra_body": {},
        },
        "codex": {
            "name": "Codex / OpenAI",
            "provider_type": "openai",
            "base_url": "https://api.openai.com/v1",
            "api_key": "",
            "model": "gpt-4.1-mini",
            "system_prompt": (
                "你是运行在用户桌面天猫精灵上的智能语音助手。回答简洁自然、口语化，善用工具和长期记忆。"
            ),
            "thinking_mode": "off",
            "reasoning_effort": "low",
            "temperature": 0.7,
            "top_p": 1.0,
            "max_tokens": 1024,
            "presence_penalty": 0.0,
            "frequency_penalty": 0.0,
            "timeout": 60,
            "max_history_turns": 12,
            "max_agent_steps": 6,
            "supports_vision": True,
            "extra_body": {},
        },
        "doubao": {
            "name": "豆包 (火山方舟)",
            "provider_type": "doubao",
            "base_url": "https://ark.cn-beijing.volces.com/api/v3",
            "api_key": "",
            "model": "doubao-1-5-lite-32k-250115",
            "system_prompt": (
                "你是运行在用户桌面天猫精灵上的智能语音助手。回答简洁自然、口语化，善用工具和长期记忆。"
            ),
            "thinking_mode": "off",
            "reasoning_effort": "low",
            "temperature": 0.7,
            "top_p": 0.9,
            "max_tokens": 1024,
            "presence_penalty": 0.0,
            "frequency_penalty": 0.0,
            "timeout": 60,
            "max_history_turns": 12,
            "max_agent_steps": 6,
            "supports_vision": True,
            "extra_body": {},
        },
        "ollama": {
            "name": "Ollama (本地)",
            "provider_type": "ollama",
            "base_url": "http://127.0.0.1:11434/v1",
            "api_key": "ollama",
            "model": "qwen3:8b",
            "system_prompt": (
                "你是运行在用户桌面天猫精灵上的本地智能语音助手。回答简洁自然、口语化，善用工具和长期记忆。"
            ),
            "thinking_mode": "off",
            "reasoning_effort": "low",
            "temperature": 0.7,
            "top_p": 0.9,
            "max_tokens": 1024,
            "presence_penalty": 0.0,
            "frequency_penalty": 0.0,
            "timeout": 90,
            "max_history_turns": 10,
            "max_agent_steps": 5,
            "supports_vision": False,
            "extra_body": {},
        },
        "custom": {
            "name": "自定义 OpenAI 兼容",
            "provider_type": "custom",
            "base_url": "http://127.0.0.1:8000/v1",
            "api_key": "",
            "model": "custom-model",
            "system_prompt": (
                "你是运行在用户桌面天猫精灵上的智能语音助手。回答简洁自然、口语化，善用工具和长期记忆。"
            ),
            "thinking_mode": "off",
            "reasoning_effort": "medium",
            "temperature": 0.7,
            "top_p": 1.0,
            "max_tokens": 1024,
            "presence_penalty": 0.0,
            "frequency_penalty": 0.0,
            "timeout": 60,
            "max_history_turns": 12,
            "max_agent_steps": 6,
            "supports_vision": True,
            "extra_body": {},
        },
    },
    "tools_enabled": {
        "save_user_memory": True,
        "read_memory": True,
        "record_diet": True,
        "get_diet_summary": True,
        "get_current_time": True,
        "web_search": True,
        "fetch_webpage": True,
        "capture_speaker_screen": True,
        "take_camera_photo": True,
        "control_speaker": True,
    },
}


def _deep_merge(base: dict, override: dict) -> dict:
    result = dict(base)
    for k, v in override.items():
        if isinstance(v, dict) and isinstance(result.get(k), dict):
            result[k] = _deep_merge(result[k], v)
        else:
            result[k] = v
    return result


class ConfigStore:
    def __init__(self, path: Path = CONFIG_FILE):
        self.path = path
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.data: Dict[str, Any] = self.load()

    def load(self) -> Dict[str, Any]:
        if not self.path.exists():
            self.save(DEFAULT_CONFIG)
            return json.loads(json.dumps(DEFAULT_CONFIG))
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            merged = _deep_merge(DEFAULT_CONFIG, raw)
            return merged
        except Exception:
            return json.loads(json.dumps(DEFAULT_CONFIG))

    def save(self, data: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        if data is not None:
            self.data = data
        self.path.write_text(
            json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8"
        )
        return self.data

    def get_active_profile(self) -> Dict[str, Any]:
        pid = self.data.get("active_profile", "deepseek")
        profiles = self.data.get("profiles", {})
        if pid not in profiles:
            pid = next(iter(profiles.keys()))
        return profiles[pid]


config_store = ConfigStore()
