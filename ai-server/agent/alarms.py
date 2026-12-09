"""Persistent Alarm, Memo Reminder & Countdown Timer manager for GenieAI."""
from __future__ import annotations

import asyncio
import json
import time
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Callable, Coroutine, Dict, List, Optional

DATA_DIR = Path(__file__).resolve().parent.parent / "data"
ALARMS_FILE = DATA_DIR / "alarms.json"


class AlarmManager:
    def __init__(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        self.items: List[Dict[str, Any]] = self._load()
        self.on_trigger: Optional[Callable[[Dict[str, Any]], Coroutine[Any, Any, None]]] = None
        self._task: Optional[asyncio.Task] = None
        self._fired_keys: set[str] = set()

    def _load(self) -> List[Dict[str, Any]]:
        if ALARMS_FILE.exists():
            try:
                data = json.loads(ALARMS_FILE.read_text(encoding="utf-8"))
                if isinstance(data, list):
                    return data
            except Exception:
                pass
        return []

    def _save(self) -> None:
        try:
            ALARMS_FILE.write_text(json.dumps(self.items, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

    def start(self) -> None:
        if self._task and not self._task.done():
            return
        self._task = asyncio.create_task(self._tick_loop())

    async def stop(self) -> None:
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass

    def list_items(self) -> List[Dict[str, Any]]:
        now = time.time()
        out = []
        for it in self.items:
            c = dict(it)
            if c.get("kind") == "timer" and c.get("enabled"):
                rem = max(0, int(c.get("end_ts", 0) - now))
                c["remaining_sec"] = rem
            out.append(c)
        return out

    def get_summary(self) -> Dict[str, Any]:
        now = time.time()
        active_alarms = [x for x in self.items if x.get("kind") in ("alarm", "reminder") and x.get("enabled")]
        active_timers = [x for x in self.items if x.get("kind") == "timer" and x.get("enabled") and x.get("end_ts", 0) > now]
        next_timer_sec = min((int(x["end_ts"] - now) for x in active_timers), default=None)
        return {
            "active_count": len(active_alarms) + len(active_timers),
            "alarm_count": len(active_alarms),
            "timer_count": len(active_timers),
            "next_timer_sec": next_timer_sec,
        }

    def add_alarm(self, time_hm: str, note: str = "闹钟提醒", repeat: str = "once") -> Dict[str, Any]:
        time_hm = time_hm.strip()
        item = {
            "id": uuid.uuid4().hex[:8],
            "kind": "alarm",
            "time": time_hm,
            "repeat": repeat if repeat in ("once", "daily", "weekdays") else "once",
            "note": (note or "闹钟时间到了").strip(),
            "enabled": True,
            "created_at": datetime.now().strftime("%Y-%m-%d %H:%M"),
        }
        self.items.append(item)
        self._save()
        return item

    def add_reminder(self, run_at: str, note: str) -> Dict[str, Any]:
        item = {
            "id": uuid.uuid4().hex[:8],
            "kind": "reminder",
            "run_at": run_at.strip(),
            "note": (note or "备忘提醒").strip(),
            "enabled": True,
            "created_at": datetime.now().strftime("%Y-%m-%d %H:%M"),
        }
        self.items.append(item)
        self._save()
        return item

    def add_timer(self, duration_sec: int, note: str = "倒计时") -> Dict[str, Any]:
        sec = max(5, int(duration_sec))
        item = {
            "id": uuid.uuid4().hex[:8],
            "kind": "timer",
            "duration_sec": sec,
            "end_ts": time.time() + sec,
            "note": (note or "倒计时结束").strip(),
            "enabled": True,
            "created_at": datetime.now().strftime("%H:%M:%S"),
        }
        self.items.append(item)
        self._save()
        return item

    def toggle_item(self, item_id: str, enabled: Optional[bool] = None) -> Optional[Dict[str, Any]]:
        for it in self.items:
            if it["id"] == item_id:
                it["enabled"] = (not it.get("enabled", True)) if enabled is None else bool(enabled)
                if it.get("kind") == "timer" and it["enabled"]:
                    it["end_ts"] = time.time() + int(it.get("duration_sec", 60))
                self._save()
                return it
        return None

    def delete_item(self, item_id: str) -> bool:
        before = len(self.items)
        self.items = [x for x in self.items if x["id"] != item_id]
        if len(self.items) != before:
            self._save()
            return True
        return False

    def clear_kind(self, kind: str) -> int:
        before = len(self.items)
        self.items = [x for x in self.items if x.get("kind") != kind]
        removed = before - len(self.items)
        if removed:
            self._save()
        return removed

    async def _tick_loop(self) -> None:
        while True:
            try:
                now_ts = time.time()
                now_dt = datetime.now()
                cur_hm = now_dt.strftime("%H:%M")
                cur_ymdhm = now_dt.strftime("%Y-%m-%d %H:%M")
                wd = now_dt.weekday()  # 0=Mon..6=Sun
                changed = False

                for it in list(self.items):
                    if not it.get("enabled"):
                        continue
                    kind = it.get("kind")
                    fire_key = ""
                    should_fire = False

                    if kind == "timer":
                        if now_ts >= float(it.get("end_ts", 0)):
                            should_fire = True
                            fire_key = f"timer:{it['id']}:{int(it.get('end_ts', 0))}"
                            it["enabled"] = False
                            changed = True
                    elif kind == "alarm":
                        if it.get("time") == cur_hm:
                            rep = it.get("repeat", "once")
                            if rep == "weekdays" and wd >= 5:
                                continue
                            fire_key = f"alarm:{it['id']}:{cur_ymdhm}"
                            if fire_key not in self._fired_keys:
                                should_fire = True
                                if rep == "once":
                                    it["enabled"] = False
                                    changed = True
                    elif kind == "reminder":
                        if it.get("run_at") == cur_ymdhm or it.get("run_at") == cur_hm:
                            fire_key = f"rem:{it['id']}:{cur_ymdhm}"
                            if fire_key not in self._fired_keys:
                                should_fire = True
                                it["enabled"] = False
                                changed = True

                    if should_fire and fire_key not in self._fired_keys:
                        self._fired_keys.add(fire_key)
                        if len(self._fired_keys) > 200:
                            self._fired_keys.clear()
                        if self.on_trigger:
                            asyncio.create_task(self.on_trigger(dict(it)))

                if changed:
                    self._save()
            except asyncio.CancelledError:
                break
            except Exception:
                pass
            await asyncio.sleep(1.0)


alarm_manager = AlarmManager()
