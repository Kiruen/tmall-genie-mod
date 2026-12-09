"""Stdio MCP bridge for desktop AI agents (Antigravity / Codex / Claude / Cursor).
Forwards JSON-RPC lines over stdin/stdout to http://127.0.0.1:8765/mcp.
"""
import json
import os
import sys
import urllib.request

MCP_URL = os.environ.get("GENIE_MCP_URL", "http://127.0.0.1:8765/mcp")


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = urllib.request.Request(
                MCP_URL,
                data=line.encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=60) as resp:
                body = resp.read().decode("utf-8")
            # Ignore responses for notifications without id
            parsed = json.loads(line)
            if "id" in parsed:
                sys.stdout.write(body + "\n")
                sys.stdout.flush()
        except Exception as e:
            try:
                parsed = json.loads(line)
                if "id" in parsed:
                    err = {
                        "jsonrpc": "2.0",
                        "id": parsed["id"],
                        "error": {"code": -32000, "message": str(e)},
                    }
                    sys.stdout.write(json.dumps(err, ensure_ascii=False) + "\n")
                    sys.stdout.flush()
            except Exception:
                pass


if __name__ == "__main__":
    main()
