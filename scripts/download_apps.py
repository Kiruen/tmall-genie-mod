import httpx
from pathlib import Path

out_dir = Path(r"C:\Projects\Capable\tmall-genie-mod\tools\apps")
out_dir.mkdir(parents=True, exist_ok=True)

repos = [
    ("lx-music", "lyswhut/lx-music-mobile", ["armeabi-v7a", "universal", ".apk"]),
    ("bbll", "xiaye13579/BBLL", ["armeabi-v7a", "universal", ".apk"]),
    ("smarttube", "yuliskov/SmartTube", ["armeabi-v7a", "stable", ".apk"]),
]

with httpx.Client(timeout=90, follow_redirects=True, headers={"User-Agent": "GenieMod/1.0"}) as cli:
    for tag, repo, prefs in repos:
        r = cli.get(f"https://api.github.com/repos/{repo}/releases/latest")
        if r.status_code != 200:
            print(tag, "release error:", r.status_code)
            continue
        assets = [a for a in r.json().get("assets", []) if a["name"].endswith(".apk")]
        chosen = None
        for kw in prefs:
            for a in assets:
                nl = a["name"].lower()
                if kw in nl and "arm64" not in nl and "x86" not in nl:
                    chosen = a
                    break
            if chosen:
                break
        if not chosen and assets:
            chosen = assets[0]
        if not chosen:
            print(tag, "no apk found")
            continue
        dst = out_dir / f"{tag}.apk"
        name = chosen["name"]
        mb = round(chosen["size"] / 1048576, 1)
        print(f"Downloading {tag}: {name} ({mb} MB)...", flush=True)
        with cli.stream("GET", chosen["browser_download_url"]) as resp:
            with dst.open("wb") as f:
                for chunk in resp.iter_bytes(65536):
                    f.write(chunk)
        print(f"Saved {dst.name}: {round(dst.stat().st_size / 1048576, 1)} MB", flush=True)
