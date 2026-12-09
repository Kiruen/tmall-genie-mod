import json
import subprocess
import threading
from pathlib import Path
from typing import Optional

_PS_WORKER = r"""
Add-Type -AssemblyName System.Speech
$synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Write-Output "READY"
while ($true) {
    $line = [Console]::In.ReadLine()
    if ($null -eq $line) { break }
    try {
        $req = $line | ConvertFrom-Json
        $voice = $req.voice
        if ($voice) {
            try { $synth.SelectVoice($voice) } catch {}
        }
        $rate = 0
        if ($null -ne $req.rate) { $rate = [int]$req.rate }
        $synth.Rate = [Math]::Max(-10, [Math]::Min(10, $rate))
        $synth.SetOutputToWaveFile($req.out)
        $synth.Speak($req.text)
        $synth.SetOutputToNull()
        Write-Output "OK"
    } catch {
        Write-Output ("ERR:" + $_.Exception.Message)
    }
}
"""


class LocalTTSEngine:
    def __init__(self):
        self._lock = threading.Lock()
        self._proc: Optional[subprocess.Popen] = None

    def _ensure_started(self):
        if self._proc is not None and self._proc.poll() is None:
            return
        self._proc = subprocess.Popen(
            ["powershell", "-NoProfile", "-Command", _PS_WORKER],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            bufsize=1,
        )
        assert self._proc.stdout is not None
        ready = self._proc.stdout.readline().strip()
        if ready != "READY":
            raise RuntimeError(f"Local TTS worker failed to start: {ready}")

    def synthesize(self, text: str, out_path: Path, voice: str = "Microsoft Yaoyao", rate: int = 1) -> bool:
        with self._lock:
            self._ensure_started()
            assert self._proc and self._proc.stdin and self._proc.stdout
            payload = json.dumps(
                {"text": text, "out": str(out_path), "voice": voice, "rate": rate},
                ensure_ascii=False,
            )
            self._proc.stdin.write(payload + "\n")
            self._proc.stdin.flush()
            resp = self._proc.stdout.readline().strip()
            return resp == "OK" and out_path.exists() and out_path.stat().st_size > 200


local_tts = LocalTTSEngine()
