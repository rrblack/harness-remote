import json
import os
import subprocess
import sys

HERE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, HERE)
import edit_demo as e  # noqa: E402
import make_assets as A  # noqa: E402


def run(cmd, what):
    cmd = [c if c != "error" else "warning" for c in cmd]
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("returncode:", r.returncode, hex(r.returncode & 0xFFFFFFFF))
    print("stderr tail:", r.stderr[-3000:])
    if r.returncode != 0:
        sys.exit(1)


e.run = run
os.chdir(HERE)
meta = json.load(open("scenes.json", encoding="utf-8"))
sc = [s for s in meta["scenes"] if s["id"] == "vibe"][0]
geo = e.make_phone_overlays("build", 1080, 2424)
fr = e.detect_freezes("raw_phone.mp4")
e.render_scene(6, sc, os.path.join(A.ASSETS, "panel_scene6.png"), "raw_phone.mp4", geo, meta["blur"], "build",
               False, 1080, 2424, meta["screen"], fr)
