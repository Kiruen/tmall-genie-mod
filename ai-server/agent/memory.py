import json
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List

BASE_DIR = Path(__file__).resolve().parent.parent
MEMORY_DIR = BASE_DIR / "data" / "memory"
DAILY_DIR = MEMORY_DIR / "daily"
USER_MD = MEMORY_DIR / "USER.md"
MEMORY_MD = MEMORY_DIR / "MEMORY.md"
DIET_FILE = MEMORY_DIR / "diet_log.json"
CHAT_HISTORY_FILE = MEMORY_DIR / "chat_history.jsonl"


class MemoryStore:
    def __init__(self):
        MEMORY_DIR.mkdir(parents=True, exist_ok=True)
        DAILY_DIR.mkdir(parents=True, exist_ok=True)
        if not USER_MD.exists():
            USER_MD.write_text(
                "# 用户档案 (USER.md)\n\n"
                "- 称呼：主人\n"
                "- 喜好与习惯：\n",
                encoding="utf-8",
            )
        if not MEMORY_MD.exists():
            MEMORY_MD.write_text(
                "# 长期记忆 (MEMORY.md)\n\n"
                "记录重要事实、约定、备忘与长期偏好。\n",
                encoding="utf-8",
            )
        if not DIET_FILE.exists():
            DIET_FILE.write_text("[]", encoding="utf-8")

    def read_user_md(self) -> str:
        return USER_MD.read_text(encoding="utf-8")

    def write_user_md(self, content: str) -> None:
        USER_MD.write_text(content, encoding="utf-8")

    def read_memory_md(self) -> str:
        return MEMORY_MD.read_text(encoding="utf-8")

    def write_memory_md(self, content: str) -> None:
        MEMORY_MD.write_text(content, encoding="utf-8")

    def append_memory(self, target: str, entry: str) -> str:
        ts = datetime.now().strftime("%Y-%m-%d %H:%M")
        line = f"\n- [{ts}] {entry.strip()}"
        if target.lower() in ("user", "user.md"):
            with USER_MD.open("a", encoding="utf-8") as f:
                f.write(line)
            return f"已写入 USER.md: {entry.strip()}"
        else:
            with MEMORY_MD.open("a", encoding="utf-8") as f:
                f.write(line)
            return f"已写入 MEMORY.md: {entry.strip()}"

    def append_daily_log(self, user_text: str, assistant_text: str, record: Dict[str, Any] = None) -> None:
        today = datetime.now().strftime("%Y-%m-%d")
        daily_file = DAILY_DIR / f"{today}.md"
        ts = datetime.now().strftime("%H:%M:%S")
        if not daily_file.exists():
            daily_file.write_text(f"# {today} 完整对话记录\n\n", encoding="utf-8")
        spk = (record or {}).get("speaker") or ""
        src = (record or {}).get("source") or "voice"
        tools = [t.get("name", "") for t in ((record or {}).get("tools") or [])]
        meta = f"[{src}" + (f" · {spk}" if spk else "") + (f" · 工具:{','.join(tools)}" if tools else "") + "]"
        with daily_file.open("a", encoding="utf-8") as f:
            f.write(f"### {ts} {meta}\n- **用户**：{user_text}\n- **助手**：{assistant_text}\n\n")
        if record is not None:
            full_rec = {"date": today, **record}
            with CHAT_HISTORY_FILE.open("a", encoding="utf-8") as jf:
                jf.write(json.dumps(full_rec, ensure_ascii=False) + "\n")

    def load_recent_chat_history(self, limit: int = 100) -> List[Dict[str, Any]]:
        if not CHAT_HISTORY_FILE.exists():
            return []
        lines = CHAT_HISTORY_FILE.read_text(encoding="utf-8", errors="ignore").splitlines()
        out: List[Dict[str, Any]] = []
        for ln in lines[-limit:]:
            ln = ln.strip()
            if not ln:
                continue
            try:
                out.append(json.loads(ln))
            except Exception:
                pass
        return out

    def list_daily_logs(self) -> List[str]:
        return sorted([p.stem for p in DAILY_DIR.glob("*.md")], reverse=True)

    def read_daily_log(self, date_str: str) -> str:
        p = DAILY_DIR / f"{date_str}.md"
        return p.read_text(encoding="utf-8") if p.exists() else ""

    def record_diet(self, meal: str, items: str, total_kcal: float) -> Dict[str, Any]:
        records = self.get_diet_records()
        now = datetime.now()
        rec = {
            "id": int(now.timestamp() * 1000),
            "date": now.strftime("%Y-%m-%d"),
            "time": now.strftime("%H:%M"),
            "meal": meal,
            "items": items,
            "kcal": round(float(total_kcal), 1),
        }
        records.append(rec)
        DIET_FILE.write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding="utf-8")
        today_total = sum(r["kcal"] for r in records if r["date"] == rec["date"])
        return {"record": rec, "today_total_kcal": round(today_total, 1)}

    def get_diet_records(self, date_str: str = "") -> List[Dict[str, Any]]:
        try:
            records = json.loads(DIET_FILE.read_text(encoding="utf-8"))
        except Exception:
            records = []
        if date_str:
            return [r for r in records if r.get("date") == date_str]
        return records

    def delete_diet_record(self, rec_id: int) -> bool:
        records = self.get_diet_records()
        new_records = [r for r in records if r.get("id") != rec_id]
        if len(new_records) != len(records):
            DIET_FILE.write_text(json.dumps(new_records, ensure_ascii=False, indent=2), encoding="utf-8")
            return True
        return False

    def build_memory_prompt(self) -> str:
        today = datetime.now().strftime("%Y-%m-%d")
        today_diet = self.get_diet_records(today)
        diet_total = sum(r["kcal"] for r in today_diet)
        parts = [
            f"当前时间：{datetime.now().strftime('%Y-%m-%d %H:%M:%S %A')}",
            "=== 用户长期档案 (USER.md) ===",
            self.read_user_md().strip(),
            "=== 长期记忆 (MEMORY.md) ===",
            self.read_memory_md().strip(),
            f"=== 今日饮食累计 ({today})：共 {round(diet_total, 1)} 千卡，{len(today_diet)} 笔记录 ===",
        ]
        return "\n".join(parts)


memory_store = MemoryStore()
