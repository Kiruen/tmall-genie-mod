import http.server
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
import re

import sys

SRC = sys.argv[1] if len(sys.argv) > 1 else "profile.yaml"
SERIAL = sys.argv[2] if len(sys.argv) > 2 else ""


def adb(*args):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, encoding="utf-8", errors="ignore")


def dump_ui():
    adb("shell", "uiautomator dump /sdcard/ui.xml")
    xml = adb("shell", "cat /sdcard/ui.xml").stdout
    items = []
    try:
        root = ET.fromstring(xml[xml.find("<"):])
        for node in root.iter("node"):
            txt = (node.attrib.get("text") or "").strip()
            desc = (node.attrib.get("content-desc") or "").strip()
            rid = (node.attrib.get("resource-id") or "").split("/")[-1]
            bounds = node.attrib.get("bounds", "")
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
            if not m:
                continue
            x1, y1, x2, y2 = map(int, m.groups())
            cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
            label = txt or desc
            if label or rid:
                items.append((label, rid, cx, cy, bounds))
    except Exception as e:
        print("XML parse err:", e)
    return items


def main():
    data = open(SRC, "rb").read()
    served = threading.Event()

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/yaml; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            print("SERVED YAML TO:", self.client_address)
            served.set()

        def log_message(self, *args):
            pass

    srv = http.server.HTTPServer(("0.0.0.0", 8769), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()

    cmd = "am start -a android.intent.action.VIEW -d 'clash://install-config?url=http%3A%2F%2F192.168.0.168%3A8769%2FOhio-Hy2.yaml&name=Ohio-Hy2' com.github.metacubex.clash.meta"
    r = adb("shell", cmd)
    print("am start:", r.stdout.strip(), r.stderr.strip())
    time.sleep(2.5)

    ui = dump_ui()
    print("=== UI after deep link ===")
    for it in ui:
        print(" ", it)

    # Tap Save icon (usually resource-id action_view or save, or top right)
    save_btn = next((it for it in ui if it[0] in ("保存", "Save") or "save" in it[1].lower() or "action_view" in it[1].lower()), None)
    if save_btn:
        print("Tapping save:", save_btn)
        adb("shell", "input", "tap", str(save_btn[2]), str(save_btn[3]))
        ok = served.wait(timeout=12)
        print("YAML downloaded by Clash:", ok)
        time.sleep(2.5)
        print("=== UI after save ===")
        for it in dump_ui():
            print(" ", it)

    srv.shutdown()


if __name__ == "__main__":
    main()
