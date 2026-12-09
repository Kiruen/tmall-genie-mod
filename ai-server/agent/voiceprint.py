import json
import math
import wave
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import numpy as np

from agent.config import BASE_DIR

VP_DIR = BASE_DIR / "data" / "voiceprints"
VP_DIR.mkdir(parents=True, exist_ok=True)
VP_DB = VP_DIR / "speakers.json"

ENROLL_PROMPTS = [
    "今天的天空很蓝，公园里的树叶轻轻摇动，我喜欢这样安静的下午。",
    "早上我喜欢打开窗户，让新鲜空气吹进房间，再泡一杯热茶。",
    "天猫精灵你好，请记住我的声音特征，以后听见我说话就知道是我。",
]


def _hz_to_mel(hz: np.ndarray) -> np.ndarray:
    return 2595.0 * np.log10(1.0 + hz / 700.0)


def _mel_to_hz(mel: np.ndarray) -> np.ndarray:
    return 700.0 * (10.0 ** (mel / 2595.0) - 1.0)


def extract_embedding_from_wav(wav_path: Path) -> Optional[List[float]]:
    """Lightweight MFCC + Delta + Stats speaker embedding (pure NumPy, 16kHz PCM WAV)."""
    try:
        with wave.open(str(wav_path), "rb") as wf:
            sr = wf.getframerate()
            n_ch = wf.getnchannels()
            sw = wf.getsampwidth()
            raw = wf.readframes(wf.getnframes())
    except Exception:
        return None

    if sw != 2 or not raw:
        return None

    sig = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    if n_ch > 1:
        sig = sig.reshape(-1, n_ch).mean(axis=1)

    if len(sig) < sr // 4:
        return None

    # Pre-emphasis
    sig = np.append(sig[0], sig[1:] - 0.97 * sig[:-1])

    # Framing (25ms window, 10ms hop)
    frame_len = int(0.025 * sr)
    frame_step = int(0.010 * sr)
    n_fft = 512
    num_frames = max(1, (len(sig) - frame_len) // frame_step + 1)
    idx = (
        np.tile(np.arange(0, frame_len), (num_frames, 1))
        + np.tile(np.arange(0, num_frames * frame_step, frame_step), (frame_len, 1)).T
    )
    if idx[-1, -1] >= len(sig):
        pad = idx[-1, -1] - len(sig) + 1
        sig = np.pad(sig, (0, pad))
    frames = sig[idx]

    # Simple energy VAD to drop silence frames
    energies = np.mean(frames ** 2, axis=1)
    thr = max(1e-5, float(np.percentile(energies, 35)))
    voiced = frames[energies >= thr]
    if len(voiced) < 8:
        voiced = frames

    voiced = voiced * np.hamming(frame_len)
    mag = np.abs(np.fft.rfft(voiced, n=n_fft))
    power = (1.0 / n_fft) * (mag ** 2)

    # 26 Mel filterbanks
    n_filt = 26
    low_mel = _hz_to_mel(np.array([80.0]))[0]
    high_mel = _hz_to_mel(np.array([min(7600.0, sr / 2.0)]))[0]
    mel_pts = np.linspace(low_mel, high_mel, n_filt + 2)
    hz_pts = _mel_to_hz(mel_pts)
    bins = np.floor((n_fft + 1) * hz_pts / sr).astype(int)

    fbank = np.zeros((n_filt, n_fft // 2 + 1), dtype=np.float32)
    for m in range(1, n_filt + 1):
        l, c, r = bins[m - 1], bins[m], bins[m + 1]
        for k in range(l, c):
            fbank[m - 1, k] = (k - l) / max(1, (c - l))
        for k in range(c, r):
            fbank[m - 1, k] = (r - k) / max(1, (r - c))

    fb_feat = np.dot(power, fbank.T)
    fb_feat = np.where(fb_feat == 0, np.finfo(float).eps, fb_feat)
    log_fb = np.log(fb_feat)

    # DCT-II for 20 MFCCs (drop c0 energy)
    n_mfcc = 20
    n_idx = np.arange(n_filt)
    k_idx = np.arange(1, n_mfcc + 1)[:, None]
    dct_mat = np.cos(math.pi * k_idx * (n_idx + 0.5) / n_filt)
    mfcc = np.dot(log_fb, dct_mat.T)

    # CMVN normalization per utterance
    mfcc = mfcc - np.mean(mfcc, axis=0, keepdims=True)
    delta = np.diff(mfcc, axis=0, prepend=mfcc[:1])

    feat = np.concatenate(
        [
            np.mean(mfcc, axis=0),
            np.std(mfcc, axis=0),
            np.mean(np.abs(delta), axis=0),
            np.std(delta, axis=0),
        ]
    )
    norm = float(np.linalg.norm(feat))
    if norm < 1e-8:
        return None
    return (feat / norm).tolist()


def _cosine(a: List[float], b: List[float]) -> float:
    va = np.asarray(a, dtype=np.float32)
    vb = np.asarray(b, dtype=np.float32)
    denom = float(np.linalg.norm(va) * np.linalg.norm(vb))
    if denom < 1e-8:
        return 0.0
    return float(np.dot(va, vb) / denom)


class VoiceprintStore:
    def __init__(self):
        self.data: Dict[str, Any] = self._load()

    def _load(self) -> Dict[str, Any]:
        if not VP_DB.exists():
            init = {"enabled": True, "threshold": 0.72, "speakers": {}}
            VP_DB.write_text(json.dumps(init, ensure_ascii=False, indent=2), encoding="utf-8")
            return init
        try:
            return json.loads(VP_DB.read_text(encoding="utf-8"))
        except Exception:
            return {"enabled": True, "threshold": 0.72, "speakers": {}}

    def _save(self):
        VP_DB.write_text(json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8")

    def list_speakers(self) -> Dict[str, Any]:
        speakers_summary = []
        for sid, s in self.data.get("speakers", {}).items():
            speakers_summary.append(
                {
                    "id": sid,
                    "name": s.get("name", sid),
                    "role": s.get("role", ""),
                    "samples": len(s.get("embeddings", [])),
                    "updated_at": s.get("updated_at", ""),
                }
            )
        return {
            "enabled": self.data.get("enabled", True),
            "threshold": self.data.get("threshold", 0.72),
            "prompts": ENROLL_PROMPTS,
            "speakers": speakers_summary,
        }

    def set_settings(self, enabled: Optional[bool] = None, threshold: Optional[float] = None):
        if enabled is not None:
            self.data["enabled"] = bool(enabled)
        if threshold is not None:
            self.data["threshold"] = max(0.5, min(0.95, float(threshold)))
        self._save()

    def enroll_from_wav(self, name: str, role: str, wav_path: Path) -> Dict[str, Any]:
        emb = extract_embedding_from_wav(wav_path)
        if emb is None:
            return {"ok": False, "error": "录音太短或未采集到有效人声，请靠近音箱清晰朗读"}

        sid = name.strip()
        speakers = self.data.setdefault("speakers", {})
        entry = speakers.get(sid) or {
            "name": sid,
            "role": role.strip() or sid,
            "embeddings": [],
        }
        if role.strip():
            entry["role"] = role.strip()
        entry["embeddings"].append(emb)
        entry["embeddings"] = entry["embeddings"][-10:]
        entry["updated_at"] = datetime.now().strftime("%Y-%m-%d %H:%M")
        speakers[sid] = entry
        self._save()
        return {
            "ok": True,
            "speaker": sid,
            "samples": len(entry["embeddings"]),
            "message": f"已录入 {sid} 的第 {len(entry['embeddings'])} 段声纹样本",
        }

    def delete_speaker(self, sid: str) -> bool:
        if sid in self.data.get("speakers", {}):
            del self.data["speakers"][sid]
            self._save()
            return True
        return False

    def identify_from_wav(self, wav_path: Path) -> Dict[str, Any]:
        if not self.data.get("enabled", True):
            return {"matched": False, "reason": "disabled"}
        speakers = self.data.get("speakers", {})
        if not speakers:
            return {"matched": False, "reason": "no_speakers"}

        emb = extract_embedding_from_wav(wav_path)
        if emb is None:
            return {"matched": False, "reason": "empty_audio"}

        best_name = ""
        best_role = ""
        best_score = -1.0
        scores = {}
        for sid, s in speakers.items():
            embs = s.get("embeddings") or []
            if not embs:
                continue
            # Compare against centroid + max sample score
            centroid = np.mean(np.asarray(embs, dtype=np.float32), axis=0)
            c_score = _cosine(emb, centroid.tolist())
            m_score = max(_cosine(emb, e) for e in embs)
            score = 0.6 * c_score + 0.4 * m_score
            scores[sid] = round(score, 4)
            if score > best_score:
                best_score = score
                best_name = s.get("name", sid)
                best_role = s.get("role", sid)

        thr = float(self.data.get("threshold", 0.72))
        matched = best_score >= thr
        return {
            "matched": matched,
            "speaker": best_name if matched else "未知访客",
            "role": best_role if matched else "访客",
            "score": round(best_score, 4),
            "threshold": thr,
            "all_scores": scores,
        }


voiceprint_store = VoiceprintStore()
