"""Drive the Harness Remote app on the phone (adb + uiautomator) while scrcpy records it.

Outputs (next to this script):
  raw_phone.mp4   screen recording (scrcpy records to .mkv, which survives any stop, then remuxed)
  scenes.json     scene markers in seconds of raw_phone.mp4, "fast" intervals (waits) per scene,
                  and privacy blur windows (other chats' titles, recent folders) for the editor
  record_log.txt  per-step log with timestamps

Usage:
  py -3 record_demo.py              full run (records)
  py -3 record_demo.py --no-record  rehearse the drive without recording
  py -3 record_demo.py --dump       print the elements on the current screen and exit
  py -3 record_demo.py --resync -0.2 shift scenes.json (markers, events) and rebuild blur windows, no phone
  py -3 record_demo.py --restore-ime put SwiftKey back as the default keyboard (manual recovery)

Exit codes: 0 ok, 2 phone not connected, 3 required step failed / bridge unreachable, 4 recorder failed.
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = "dev.kyleporter.harnessremote"
WINGET = os.path.expandvars(r"%LOCALAPPDATA%\Microsoft\WinGet")

# The Bionic project that gets the new chat (and hello.txt). It must be a project whose Bionic working
# directory is its own workspace: the app's Artifacts panel lists the workspace, so with a custom working
# directory (e.g. "Harness Remote E2E" -> HR-E2E-workdir) hello.txt is written elsewhere and never listed.
# "Orchestration" has an empty workspace, so the panel shows just hello.txt.
BIONIC_PROJECT = os.environ.get("DEMO_BIONIC_PROJECT", "Orchestration")
# Folder for the Claude API chat (typed into the folder field instead of the most recent folder).
VIBE_FOLDER = os.environ.get("DEMO_VIBE_FOLDER", HERE)

BIONIC_PROMPT = "Create a file called hello.txt in this folder. Content: Hello from Harness Remote"
VIBE_PROMPT = "Reply with exactly: Hello from Claude, vibe harness online"
VIBE_EXPECT = "vibe harness online"

RETRIES = 5
BACKOFF = 1.2

# Keyboards without autocorrect for typing (SwiftKey rewrites adb-typed "hello.txt" as "hello. Txt").
# Approved: switch temporarily, always restore the original default in a finally block.
TYPING_IMES = ["org.fossify.keyboard/.services.SimpleKeyboardIME",
               "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"]
FALLBACK_RESTORE_IME = "com.touchtype.swiftkey/com.touchtype.KeyboardService"
IME_STATE = {"original": None, "current": None, "tried": []}
CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


# ----------------------------------------------------------------- tools
def find_tool(exe, pkg_glob):
    p = shutil.which(exe)
    if p:
        return p
    cand = os.path.join(WINGET, "Links", exe + ".exe")
    if os.path.exists(cand):
        return cand
    pk = os.path.join(WINGET, "Packages")
    if os.path.isdir(pk):
        for d in sorted(os.listdir(pk)):
            if pkg_glob.lower() in d.lower():
                for root, _, files in os.walk(os.path.join(pk, d)):
                    if exe + ".exe" in files:
                        return os.path.join(root, exe + ".exe")
    return None


ADB = find_tool("adb", "Google.PlatformTools") or find_tool("adb", "scrcpy")
SCRCPY = find_tool("scrcpy", "Genymobile.scrcpy")

T0 = time.monotonic()
LOG_LINES = []


def log(msg):
    line = f"[{time.strftime('%H:%M:%S')} +{time.monotonic() - T0:7.2f}s] {msg}"
    print(line, flush=True)
    LOG_LINES.append(line)


def run(args, timeout=30):
    return subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace",
                          timeout=timeout, creationflags=CREATE_NO_WINDOW)


INPUT_SEQ = [0]


def adb(*args, timeout=30):
    if "input" in args[:2]:
        INPUT_SEQ[0] += 1
    return run([ADB, *args], timeout=timeout)


def sh(cmd, timeout=30):
    if cmd.startswith("input ") or cmd.startswith("monkey "):
        INPUT_SEQ[0] += 1
    return adb("shell", cmd, timeout=timeout)


def connected_devices():
    out = adb("devices").stdout
    return [ln.split()[0] for ln in out.splitlines()[1:] if ln.strip() and ln.split()[-1] == "device"]


# ----------------------------------------------------------------- UI model
class Node:
    __slots__ = ("text", "desc", "cls", "clickable", "enabled", "x1", "y1", "x2", "y2")

    def __init__(self, e):
        self.text = e.get("text", "") or ""
        self.desc = e.get("content-desc", "") or ""
        self.cls = e.get("class", "") or ""
        self.clickable = e.get("clickable") == "true"
        self.enabled = e.get("enabled") != "false"
        m = re.findall(r"\d+", e.get("bounds", "[0,0][0,0]"))
        self.x1, self.y1, self.x2, self.y2 = (int(v) for v in m[:4])

    @property
    def cx(self):
        return (self.x1 + self.x2) // 2

    @property
    def cy(self):
        return (self.y1 + self.y2) // 2

    @property
    def label(self):
        return self.text or self.desc

    def __repr__(self):
        flags = ("C" if self.clickable else "-") + ("E" if self.enabled else "d")
        return f"<{self.cls.split('.')[-1]} {flags} text={self.text!r} desc={self.desc!r} " \
               f"[{self.x1},{self.y1}][{self.x2},{self.y2}]>"


SCREEN = {"w": 1080, "h": 2400}
EVENTS = []  # ("tap", t) and ("dump", t, kind, boxes) for the privacy blur windows


def dump():
    """Return the list of nodes on screen (empty list if the dump failed)."""
    seq0 = INPUT_SEQ[0]
    for attempt in range(3):
        t = time.monotonic()
        try:
            r = adb("exec-out", "uiautomator", "dump", "/dev/tty", timeout=20)
            xml = r.stdout
            if "<hierarchy" not in xml:
                sh("uiautomator dump /sdcard/hr_demo_dump.xml", timeout=20)
                xml = adb("exec-out", "cat", "/sdcard/hr_demo_dump.xml", timeout=10).stdout
            i, j = xml.find("<?xml"), xml.rfind("</hierarchy>")
            if i < 0 or j < 0:
                raise ValueError("no hierarchy in dump output")
            root = ET.fromstring(xml[i:j + len("</hierarchy>")])
            nodes = [Node(e) for e in root.iter("node")]
            kind, boxes = private_boxes(nodes)
            EVENTS.append(("dump", (t + time.monotonic()) / 2, kind, boxes))
            LAST_DUMP[:] = [seq0, time.monotonic(), nodes]
            return nodes
        except Exception as ex:  # noqa: BLE001 - uiautomator is flaky while the UI animates
            if attempt == 2:
                log(f"  ! uiautomator dump failed: {ex}")
            time.sleep(0.6)
    return []


LAST_DUMP = []  # [input_seq, time, nodes]


def recent(max_age=3.0):
    """The last dump if nothing was typed/tapped since and it is fresh (dumps take ~2.5 s on Android 17)."""
    if LAST_DUMP and LAST_DUMP[0] == INPUT_SEQ[0] and time.monotonic() - LAST_DUMP[1] < max_age:
        return LAST_DUMP[2]
    return dump()


def fab(nodes, label):
    """Extended FAB ('New session', 'Add computer'): its label is not always exposed, so fall back to
    the clickable button in the bottom-right corner that is not a full-width card."""
    n = find(nodes, text=label)
    if n is not None:
        return n
    w, h = SCREEN["w"], SCREEN["h"]
    c = [n for n in nodes if (n.clickable or "Button" in n.cls) and n.x1 > w * 0.4 and n.x2 > w * 0.85
         and n.y1 > h * 0.8 and (n.x2 - n.x1) > w * 0.2 and (n.y2 - n.y1) < h * 0.1]
    return max(c, key=lambda n: (n.y2, n.x2 - n.x1)) if c else None


def find(nodes, text=None, contains=None, startswith=None, desc=None, desc_contains=None, cls=None,
         exclude=None, first="top"):
    hits = []
    for n in nodes:
        if text is not None and n.text != text:
            continue
        if contains is not None and contains.lower() not in n.text.lower():
            continue
        if startswith is not None and not n.text.startswith(startswith):
            continue
        if desc is not None and n.desc != desc:
            continue
        if desc_contains is not None and desc_contains.lower() not in n.desc.lower():
            continue
        if cls is not None and cls not in n.cls:
            continue
        if exclude is not None and exclude.lower() in n.text.lower():
            continue
        if n.x2 <= n.x1 or n.y2 <= n.y1:
            continue
        hits.append(n)
    if not hits:
        return None
    hits.sort(key=lambda n: (n.cy, n.cx))
    return hits[0] if first == "top" else hits[-1]


def has(nodes, **kw):
    return find(nodes, **kw) is not None


def on_screen(n):
    return 0 <= n.cy <= SCREEN["h"] - 90 and n.y2 <= SCREEN["h"] - 40


def tap(x, y):
    EVENTS.append(("tap", time.monotonic()))
    sh(f"input tap {x} {y}")


def tap_node(n, why=""):
    log(f"  tap {n.label!r} @({n.cx},{n.cy}) {why}")
    tap(n.cx, n.cy)


def swipe_up(frac=0.45):
    EVENTS.append(("tap", time.monotonic()))
    w, h = SCREEN["w"], SCREEN["h"]
    sh(f"input swipe 20 {int(h * 0.75)} 20 {int(h * (0.75 - frac))} 400")  # left padding: scrolls the page, not a nested list


def current_ime():
    return sh("settings get secure default_input_method").stdout.strip()


def switch_typing_ime():
    """Select the first enabled no-autocorrect keyboard not tried yet. Returns its id or None."""
    if IME_STATE["original"] is None:
        IME_STATE["original"] = current_ime() or FALLBACK_RESTORE_IME
        log(f"IME: original default is {IME_STATE['original']}")
    enabled = sh("ime list -s").stdout.split()
    for ime in TYPING_IMES:
        if ime in IME_STATE["tried"] or ime not in enabled:
            continue
        IME_STATE["tried"].append(ime)
        sh(f"ime set {ime}")
        time.sleep(0.5)
        if current_ime() == ime:
            IME_STATE["current"] = ime
            log(f"IME: switched to {ime} for typing")
            return ime
        log(f"IME: could not select {ime}")
    return None


def restore_ime():
    """Put the original keyboard back (always called last, from a finally block)."""
    target = IME_STATE["original"] or FALLBACK_RESTORE_IME
    if IME_STATE["original"] is None and current_ime() == target:
        return True
    for attempt in range(1, 4):
        sh(f"ime set {target}")
        time.sleep(0.5)
        now = current_ime()
        if now == target:
            log(f"IME: restored {target}")
            return True
        log(f"IME: restore attempt {attempt} failed (current: {now})")
        time.sleep(1.0)
    log(f"IME: COULD NOT RESTORE {target}. Run: adb shell ime set {target}")
    return False


def keyboard_shown():
    # mIsInputViewShown stays true while the keyboard is hidden (SwiftKey, Android 17); these two flip.
    out = sh("dumpsys input_method").stdout
    return "mInputShown=true" in out and "mWindowVisible=true" in out


def hide_keyboard():
    if keyboard_shown():
        log("  hide keyboard")
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.5)


# ----------------------------------------------------------------- privacy
# Texts that may stay readable on list screens; everything else in the list area gets blurred.
SAFE_TEXTS = {
    "Bionic \u00b7 desktop app chats", "All projects and chats on this PC", "New session", "New chat",
    "New project", "Bionic", "No chats yet", "Idle", "Running", "Needs input", "Exited", "Recent",
    "PROJECT FOLDER", "Cancel", " \u203a ", "\u203a", "Open this path",
}
SAFE_PARTS = ["hello.txt", "hello from", "vibe harness", "reply with", "· demo", "hr-e2e",
              BIONIC_PROJECT.lower(), "remote access app\\demo", "start in demo", "type a folder name"]


def demo_path_parts():
    parts = set(re.split(r"[\\/]", VIBE_FOLDER))
    parts.discard("")
    drive = VIBE_FOLDER.split("\\")[0] + "\\" if ":" in VIBE_FOLDER else None
    if drive:
        parts.add(drive)
    return parts


PATH_PARTS = demo_path_parts()


DEMO_SUBDIRS = {"assets/", "_test/", "__pycache__/", "build/"}


def is_safe_text(t):
    if not t.strip() or t in SAFE_TEXTS or t in PATH_PARTS or t in DEMO_SUBDIRS:
        return True
    if t.isupper() or t.startswith("\u2191  up to"):   # section headers, the "up to parent" row
        return True
    low = t.lower()
    return any(p in low for p in SAFE_PARTS)


def private_boxes(nodes):
    """Classify the screen and return (kind, boxes to blur in screen pixels)."""
    if not nodes:
        return None, []
    if has(nodes, text="Session settings"):
        # model ids Bionic has used: hide the local GGUF file names (one is an "Uncensored" fine-tune)
        boxes = [[n.x1, n.y1, n.x2, n.y2] for n in nodes
                 if n.text and ("gguf" in n.text.lower() or "uncensored" in n.text.lower())]
        return "settings", boxes
    if has(nodes, desc="Send"):
        return "chat", []
    top = 0
    kind = None
    if has(nodes, desc="Disconnect"):
        kind = "sessions"
        top = find(nodes, desc="Disconnect").y2 + 8
    elif has(nodes, text="New project"):
        kind = "bionic"
        top = find(nodes, text="New project").y2 + 8
    elif has(nodes, text="PROJECT FOLDER"):
        kind = "newsession"
        top = find(nodes, text="PROJECT FOLDER").y2 + 4
    if kind is None:
        return "other", []
    boxes = []
    for n in nodes:
        if not n.text or n.y1 < top or n.x2 <= n.x1 or n.y2 <= n.y1 or is_safe_text(n.text):
            continue
        if kind == "newsession" and "EditText" in n.cls:
            continue
        boxes.append([n.x1, n.y1, n.x2, n.y2])
    return kind, boxes


BLUR_PRE, BLUR_POST = 0.4, 0.6   # seconds of margin around each window (sync is good to ~0.25 s)
FIRST_FRAME_LATENCY = 0.6        # 'Recording started' -> first frame (measured on the Pixel 10)


def blur_windows(origin, dur, events=None):
    """Turn dump/tap events into [start, end, boxes] windows in video seconds: one window per screen state
    (consecutive dumps of the same screen with no tap/swipe in between share a window and their boxes)."""
    ev = sorted(EVENTS if events is None else events, key=lambda e: e[1])
    groups = []  # [start, end, kind, boxes, index_of_last_dump]
    for i, e in enumerate(ev):
        if e[0] != "dump":
            continue
        prev_t = ev[i - 1][1] if i > 0 else e[1] - 1.0   # the screen may have changed right after the previous event
        end_t = ev[i + 1][1] if i + 1 < len(ev) else e[1] + 2.0
        same_state = (groups and groups[-1][4] == i - 1 and ev[i - 1][0] == "dump" and groups[-1][2] == e[2])
        if same_state:
            g = groups[-1]
            g[1] = end_t
            g[3] += [b for b in e[3] if b not in g[3]]
            g[4] = i
        else:
            groups.append([prev_t, end_t, e[2], list(e[3]), i])

    def v(t):
        return round(min(max(t - origin, 0.0), dur), 3)

    return [{"start": v(a - BLUR_PRE), "end": v(b + BLUR_POST), "kind": k, "boxes": bx}
            for a, b, k, bx, _ in groups if bx and v(b + BLUR_POST) - v(a - BLUR_PRE) > 0.05]


def resync(delta):
    """Shift scenes.json (scenes, fast intervals, events) by `delta` seconds and rebuild the blur windows."""
    path = os.path.join(HERE, "scenes.json")
    d = json.load(open(path, encoding="utf-8"))
    dur = d["duration"]

    def sh_(t):
        return round(min(max(t + delta, 0.0), dur), 3)

    for sc in d["scenes"]:
        sc["start"], sc["end"] = sh_(sc["start"]), sh_(sc["end"])
        sc["fast"] = [[sh_(a), sh_(b)] for a, b in sc["fast"]]
    ev = []
    for e in d.get("events", []):
        e[1] = round(e[1] + delta, 3)
        ev.append(tuple(e) if e[0] == "tap" else (e[0], e[1], e[2], e[3]))
    d["blur"] = blur_windows(0.0, dur, ev)
    d["resync"] = round(d.get("resync", 0.0) + delta, 3)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(d, f, indent=2)
    print(f"scenes.json shifted by {delta:+.3f}s (total {d['resync']:+.3f}s); {len(d['blur'])} blur windows rebuilt")


def events_json(origin):
    return [[e[0], round(e[1] - origin, 3)] + ([e[2], e[3]] if e[0] == "dump" else []) for e in EVENTS]


# ----------------------------------------------------------------- recorder + scenes
class Recorder:
    def __init__(self, enabled):
        self.enabled = enabled
        self.proc = None
        self.mkv = os.path.join(HERE, "raw_phone.mkv")
        self.mp4 = os.path.join(HERE, "raw_phone.mp4")
        self.t_rec_started = None
        self.t_stop = None
        self.scenes = []
        self.cur = None
        self.out_lines = []

    def start(self):
        if not self.enabled:
            return
        if os.path.exists(self.mkv):
            os.remove(self.mkv)
        env = dict(os.environ, ADB=ADB)  # make scrcpy use the same adb (and adb server) as we do
        args = [SCRCPY, "--no-window", "--no-playback", "--no-audio", "--stay-awake",
                "--record", self.mkv, "--record-format", "mkv",
                "--video-bit-rate", "5M", "--max-fps", "30"]
        log("recorder: " + " ".join(os.path.basename(a) if a == SCRCPY else a for a in args))
        self.proc = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                     encoding="utf-8", errors="replace", env=env, cwd=HERE,
                                     creationflags=CREATE_NO_WINDOW)
        threading.Thread(target=self._reader, daemon=True).start()
        time.sleep(2.0)
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError("scrcpy exited early:\n" + "\n".join(self.out_lines[-15:]))
            # mkv output is buffered, so the file can stay empty for a while: trust scrcpy's own message too
            if self.t_rec_started is not None or (os.path.exists(self.mkv) and os.path.getsize(self.mkv) > 0):
                break
            time.sleep(0.3)
        else:
            self.kill()
            raise RuntimeError("scrcpy did not start recording:\n" + "\n".join(self.out_lines[-15:]))
        log("recorder running")

    def kill(self):
        if self.proc is not None and self.proc.poll() is None:
            self.proc.kill()
            self.proc.wait(timeout=5)

    def _reader(self):
        for line in self.proc.stdout:
            line = line.rstrip()
            self.out_lines.append(line)
            if "Recording started" in line and self.t_rec_started is None:
                self.t_rec_started = time.monotonic()
            print("    [scrcpy] " + line, flush=True)

    def stop(self):
        if not self.enabled or self.proc is None:
            return
        self.t_stop = time.monotonic()
        log("recorder: stopping (ending the device-side stream so scrcpy finalizes the file)")
        sh("pkill -f com.genymobile.scrcpy.Server; true")
        try:
            self.proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            log("recorder: still running, terminating")
            self.proc.terminate()
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        log(f"recorder: exited ({self.proc.returncode})")
        r = run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", self.mkv, "-c", "copy",
                 "-an", "-movflags", "+faststart", self.mp4], timeout=300)
        if r.returncode != 0 or not os.path.exists(self.mp4):
            raise RuntimeError("remux to raw_phone.mp4 failed: " + r.stderr[-800:])
        os.remove(self.mkv)
        log(f"recorder: raw_phone.mp4 {os.path.getsize(self.mp4) / 1e6:.1f} MB")

    # scene markers in monotonic seconds, converted to video seconds in save()
    def scene(self, sid):
        self.end_scene()
        self.cur = {"id": sid, "start": time.monotonic(), "end": None, "fast": []}
        self.scenes.append(self.cur)
        log(f"SCENE {sid} start")

    def end_scene(self):
        if self.cur and self.cur["end"] is None:
            self.cur["end"] = time.monotonic()
            log(f"SCENE {self.cur['id']} end ({self.cur['end'] - self.cur['start']:.1f}s)")
        self.cur = None

    def fast(self, a, b):
        if self.cur and b - a > 1.0:
            self.cur["fast"].append([a, b])

    def save(self):
        self.end_scene()
        if not self.enabled:
            return
        r = run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", self.mp4])
        dur = float(r.stdout.strip())
        # Align on scrcpy's "Recording started" message + first-frame latency (measured: ~0.45 s on the
        # Pixel 10 by matching taps to scene changes). The end is not reliable: killing the stream can drop
        # the last mkv cluster (~2-3 s), which is why the take ends with a padding hold.
        end_origin = self.t_stop - dur
        if self.t_rec_started is not None:
            origin = self.t_rec_started + FIRST_FRAME_LATENCY
            log(f"sync: start-aligned; end of file is {origin - end_origin:+.2f}s short of the stop request")
        else:
            origin = end_origin
            log("sync: no 'Recording started' message, aligned on the end of the file")

        def v(t):
            return round(min(max(t - origin, 0.0), dur), 3)

        scenes = []
        for s in self.scenes:
            if not s["end"] or s["end"] - s["start"] < 0.5:
                continue
            fast = sorted([v(a), v(b)] for a, b in s["fast"])
            merged = []
            for a, b in fast:  # clip to the scene, merge overlaps
                a, b = max(a, v(s["start"])), min(b, v(s["end"]))
                if b - a <= 1.0:
                    continue
                if merged and a <= merged[-1][1]:
                    merged[-1][1] = max(merged[-1][1], b)
                else:
                    merged.append([a, b])
            scenes.append({"id": s["id"], "start": v(s["start"]), "end": v(s["end"]), "fast": merged})
        out = {"video": "raw_phone.mp4", "duration": round(dur, 3),
               "screen": [SCREEN["w"], SCREEN["h"]], "skipped": SKIPPED, "scenes": scenes,
               "blur": blur_windows(origin, dur), "events": events_json(origin)}
        with open(os.path.join(HERE, "scenes.json"), "w", encoding="utf-8") as f:
            json.dump(out, f, indent=2)
        log(f"scenes.json written ({len(scenes)} scenes, {len(out['blur'])} blur windows, video {dur:.1f}s)")


SKIPPED = []
REC = Recorder(False)


# ----------------------------------------------------------------- steps
class StepFailed(Exception):
    pass


def wait_for(pred, timeout, every=0.8, what="", fast_scene=True):
    """Poll dumps until pred(nodes) is truthy. Returns (result, nodes) or (None, nodes).
    Waits longer than 2.5 s are marked as 'fast' (sped up by the editor)."""
    start = time.monotonic()
    nodes = []
    while True:
        nodes = dump()
        res = pred(nodes) if nodes else None
        if res:
            took = time.monotonic() - start
            if fast_scene and took > 2.5:
                REC.fast(start + 0.5, time.monotonic() - 0.3)
            if what:
                log(f"  ok: {what} ({took:.1f}s)")
            return res, nodes
        if time.monotonic() - start > timeout:
            if what:
                log(f"  timeout after {timeout:.0f}s waiting for: {what}")
            return None, nodes
        time.sleep(every)


def step(name, locate, verify, required=False, verify_timeout=4.0):
    """locate(nodes) -> Node to tap (or None). verify(nodes) -> truthy when the next screen is up.
    Retries RETRIES times with BACKOFF; logs and skips (or aborts if required)."""
    log(f"STEP {name}")
    for attempt in range(1, RETRIES + 1):
        nodes = recent() if attempt == 1 else dump()
        if nodes and attempt > 1 and verify(nodes):
            log(f"  already there: {name}")
            return True
        target = locate(nodes) if nodes else None
        if target is None:
            log(f"  attempt {attempt}/{RETRIES}: element not found")
        else:
            tap_node(target, f"(attempt {attempt})")
            ok, _ = wait_for(verify, verify_timeout, what=f"{name} verified")
            if ok:
                return True
            log(f"  attempt {attempt}/{RETRIES}: next screen not verified")
        time.sleep(BACKOFF)
    msg = f"step '{name}' could not complete after {RETRIES} attempts"
    if required:
        raise StepFailed(msg)
    log(f"  SKIP: {msg}")
    SKIPPED.append(name)
    return False


def scroll_into_view(locate, max_swipes=6):
    for i in range(max_swipes + 1):
        nodes = recent() if i == 0 else dump()
        n = locate(nodes)
        if n is not None and on_screen(n):
            return n
        swipe_up()
        time.sleep(0.7)
    return None


def type_text(text, per_word=True):
    """Type word by word so it reads as typing in the video (input text needs %s for spaces)."""
    words = text.split(" ")
    for i, w in enumerate(words):
        chunk = re.sub(r"([\\'\"`$&|;<>()*?!#~])", r"\\\1", w) + ("%s" if i < len(words) - 1 else "")
        adb("shell", "input", "text", chunk)
        if per_word:
            time.sleep(0.05)


def composer(nodes):
    return find(nodes, cls="EditText")


def key1(code):
    """One key per adb call: batched DPAD presses get dropped by the keyboard."""
    adb("shell", "input", "keyevent", code)


def repair_dotted(field_text, target):
    """Fix name.ext tokens that the keyboard autocorrected ('hello. Txt', 'hello Txt'), by cursor edits.
    Returns True if something was attempted."""
    did = False
    for tok in re.findall(r"\b\w+\.\w+\b", target):
        if field_text is None or tok in field_text:
            continue
        base, ext = tok.split(".", 1)
        m = re.search(re.escape(base) + r"[.\s]*" + "[" + ext[0].upper() + ext[0].lower() + "]" + re.escape(ext[1:]),
                      field_text)
        if not m:
            continue
        log(f"  keyboard changed {tok!r} to {m.group(0)!r}: repairing")
        key1("KEYCODE_MOVE_END")
        for _ in range(len(field_text) - m.end()):
            key1("KEYCODE_DPAD_LEFT")
        for _ in range(m.end() - m.start() - len(base)):
            key1("KEYCODE_DEL")
        adb("shell", "input", "text", ext)
        for _ in range(len(ext)):
            key1("KEYCODE_DPAD_LEFT")
        adb("shell", "input", "text", ".")
        time.sleep(0.4)
        e = composer(dump())
        field_text = e.text if e else None
        if field_text and f"{base}. {ext}" in field_text:  # undo the keyboard's auto-space after the dot
            key1("KEYCODE_DEL")
            time.sleep(0.3)
            e = composer(dump())
            field_text = e.text if e else None
        key1("KEYCODE_MOVE_END")
        did = True
    return did


def type_exact(text):
    """Type like a person, then make sure the field holds exactly `text` (repairing autocorrect)."""
    type_text(text)
    time.sleep(0.6)
    e = composer(dump())
    got = e.text if e else None
    if got == text:
        log("  typed text verified")
        return True
    t0 = time.monotonic()
    repair_dotted(got, text)
    e = composer(dump())
    got = e.text if e else None
    REC.fast(t0, time.monotonic())
    if got == text:
        log("  typed text verified after repair")
        return True
    while switch_typing_ime():
        log("  retyping with the next keyboard")
        key1("KEYCODE_MOVE_END")
        for _ in range(4):
            sh("input keyevent " + " ".join(["KEYCODE_DEL"] * 40))
        type_text(text)
        time.sleep(0.6)
        e = composer(dump())
        got = e.text if e else None
        if got == text:
            log("  typed text verified")
            REC.fast(t0, time.monotonic())
            return True
    log(f"  ! message box holds {got!r} (wanted {text!r}); continuing")
    return False


def send_message(text):
    """Focus the composer, type, verify, tap Send. Returns the send time or None."""
    ed, _ = wait_for(composer, 12, what="message box")
    if not ed:
        return None
    tap_node(ed, "(focus message box)")
    time.sleep(0.8)
    type_exact(text)
    for attempt in range(1, RETRIES + 1):
        nodes = dump()
        btn = find(nodes, desc="Send")
        if btn is not None:
            tap_node(btn, f"(send, attempt {attempt})")
            t_sent = time.monotonic()
            cleared, _ = wait_for(lambda ns: (lambda e: e is None or text[:24] not in e.text)(composer(ns)), 5,
                                  fast_scene=False)
            if cleared:
                log("  sent")
                time.sleep(0.4)
                hide_keyboard()
                return t_sent
        time.sleep(BACKOFF)
    log("  ! could not send the message")
    return None


APPROVE = ("Yes", "Allow", "Allow once", "Approve", "Always allow", "Allow for this chat")


def wait_reply(timeout, done):
    """Poll until done(nodes, seen_running, running, elapsed). Auto-answers an approval card with Yes/Allow."""
    start = time.monotonic()
    seen_running = False
    while time.monotonic() - start < timeout:
        nodes = dump()
        if nodes:
            if has(nodes, text="Needs input"):
                btn = None
                for label in APPROVE:
                    btn = find(nodes, text=label) or find(nodes, startswith=label + ",") or \
                        find(nodes, startswith="1. " + label)
                    if btn is not None and btn.enabled:
                        break
                    btn = None
                if btn is not None:
                    tap_node(btn, "(approve the agent's request)")
                    time.sleep(1.0)
                    continue
            running = has(nodes, desc="Stop") or has(nodes, text="Running") or has(nodes, startswith="Thinking") \
                or has(nodes, text="Working")
            seen_running = seen_running or running
            if done(nodes, seen_running, running, time.monotonic() - start):
                log(f"  reply complete ({time.monotonic() - start:.1f}s)")
                return True
        time.sleep(1.5)
    log(f"  timeout: no complete reply after {timeout}s")
    return False


# ----------------------------------------------------------------- the demo
def app_in_front():
    out = sh("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'").stdout
    return PKG in out


def log_artifacts():
    ns = dump()
    hdr, foot = find(ns, text="Artifacts"), find(ns, text="Delete chat")
    if hdr is None:
        return
    root = find(ns, startswith="C:\\")
    names = [n.text for n in sorted(ns, key=lambda n: n.cy)
             if n.text and n.y1 > hdr.y2 and (foot is None or n.y2 < foot.y1) and n.x1 > hdr.x1 - 80
             and not n.text.startswith("C:\\") and "updated" not in n.text and n.text not in ("new", "Saved")
             and not n.text[:1].isdigit()]
    log(f"  artifacts panel: folder {root.text if root else '?'}; listed: {names}")
    if any(n.lower().startswith("hello. ") for n in names):
        log("  ! the panel lists the 'hello. Txt' file from the first take")
        SKIPPED.append("note: 'hello. Txt' visible in the Artifacts panel")


def is_home(ns):
    """The app's computers list: title + a PC status row (the FAB label is not always exposed)."""
    if has(ns, desc="Back") or has(ns, desc="Disconnect") or has(ns, desc="Send"):
        return False
    status = has(ns, text="online") or has(ns, text="offline") or has(ns, text="...")
    return has(ns, text="Add computer") or (has(ns, text="Harness Remote") and (status or has(ns, desc="Options")))


def is_sessions(ns):
    return has(ns, text="Bionic \u00b7 desktop app chats") or has(ns, desc="Disconnect")


def is_chat(ns):
    return has(ns, desc="Send") and has(ns, cls="EditText")


def model_line(ns):
    return find(ns, contains="\u25be")


def launch_app():
    sh(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1")


def go_home():
    """Back out to the computers list from wherever the app opened (never BACKs out of the app)."""
    for _ in range(8):
        if not app_in_front():
            log("  app not in front: launching it")
            launch_app()
            time.sleep(2.0)
            continue
        ns = dump()
        if is_home(ns):
            return True
        b = find(ns, desc="Close") or find(ns, desc="Back") or find(ns, desc="Disconnect") or find(ns, text="Cancel")
        if b is not None:
            tap_node(b, "(navigate home)")
        elif has(ns, text="Done"):
            tap_node(find(ns, text="Done"), "(close dialog)")
        else:
            log("  no way back found on this screen")
        time.sleep(1.0)
    return app_in_front() and is_home(dump())


def project_new_chat(ns):
    """The 'New chat' button on the BIONIC_PROJECT header row (None if the project is not on screen)."""
    name = find(ns, text=BIONIC_PROJECT)
    if name is None:
        return None
    btns = [n for n in ns if n.text == "New chat" and abs(n.cy - name.cy) < 50]
    return btns[0] if btns else None


def preflight():
    """Before recording: open the app, back out to the computers list, and check the PC shows online.
    Leaves the app on its home screen (so the recorded launch opens there), then goes to the launcher."""
    log("PREFLIGHT: open the app and check the bridge is reachable from the phone")
    launch_app()
    ok, _ = wait_for(lambda ns: app_in_front(), 15, fast_scene=False)
    if not ok or not go_home():
        log("PREFLIGHT FAILED: could not reach the app's home screen")
        return False
    online, _ = wait_for(lambda ns: find(ns, text="online"), 20, what="PC online", fast_scene=False)
    if not online:
        row = find(dump(), startswith="http")
        log("PHONE CANNOT REACH THE BRIDGE: the PC row is not 'online'"
            + (f" ({row.text})" if row else "") + ". Turn on Tailscale on the phone (or join the same network) "
            "and rerun.")
        return False
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(1.0)
    EVENTS.clear()
    return True


def demo():
    # a. launch (not used in the edit: the app may restore any chat)
    REC.scene("launch")
    log("STEP a. launch app")
    launch_app()
    ok, _ = wait_for(lambda ns: app_in_front(), 15, what="app in foreground")
    if not ok:
        raise StepFailed("the app did not come to the foreground")
    if not go_home():
        raise StepFailed("could not reach the home screen (Add computer)")

    # b. home: server list with the online PC
    REC.scene("home")
    log("STEP b. home screen, wait for the PC to show online")
    online, _ = wait_for(lambda ns: find(ns, text="online"), 15, what="PC row online")
    if not online:
        raise StepFailed("no PC shows 'online' on the home screen: the phone cannot reach the bridge "
                         "(is Tailscale on? is the bridge running?)")
    time.sleep(3.0)

    # c. open the PC -> chat list
    REC.scene("chats")
    step("c. open the PC", lambda ns: find(ns, text="online"), is_sessions, required=True, verify_timeout=10)
    ok, _ = wait_for(lambda ns: has(ns, startswith="Connected"), 15, what="connected")
    if not ok:
        raise StepFailed("the app did not connect to the bridge")
    time.sleep(2.5)

    # d. new Bionic chat in BIONIC_PROJECT
    REC.scene("bionic")
    has_bionic = step("d1. open Bionic", lambda ns: find(ns, text="Bionic \u00b7 desktop app chats"),
                      lambda ns: has(ns, text="New project"), verify_timeout=8)
    bionic_ok = False
    if has_bionic:
        wait_for(lambda ns: find(ns, text="New chat") or find(ns, startswith="No Bionic projects"), 25,
                 what="Bionic projects loaded")
        btn = scroll_into_view(project_new_chat, max_swipes=5)
        if btn is None:
            log(f"  SKIP: Bionic project '{BIONIC_PROJECT}' not found (set DEMO_BIONIC_PROJECT)")
            SKIPPED.append(f"d. Bionic project '{BIONIC_PROJECT}' not found")
        else:
            bionic_ok = step(f"d2. new chat in '{BIONIC_PROJECT}'", project_new_chat, is_chat, verify_timeout=30)
    if bionic_ok:
        time.sleep(1.0)
        t_sent = send_message(BIONIC_PROMPT)
        if t_sent:
            def bionic_done(ns, seen, running, el):
                return (seen or el > 10) and not running and has(ns, text="Idle")

            ok = wait_reply(90, bionic_done)
            REC.fast(t_sent + 1.5, time.monotonic() - 0.5)
            if not ok:
                SKIPPED.append("d. Bionic reply (timeout)")
            time.sleep(2.5)
        else:
            SKIPPED.append("d. send Bionic message")

        # e. session options -> model / effort picker
        REC.scene("settings")
        if step("e1. open session settings", model_line, lambda ns: has(ns, text="Session settings")):
            time.sleep(2.5)
            step("e2. close settings", lambda ns: find(ns, text="Done"),
                 lambda ns: not has(ns, text="Session settings"))
        time.sleep(0.6)

        # f. side panel -> artifacts -> download hello.txt
        REC.scene("files")
        if step("f1. open side panel", lambda ns: find(ns, desc="Chat options"),
                lambda ns: has(ns, text="Artifacts"), verify_timeout=5):
            f, _ = wait_for(lambda ns: find(ns, text="hello.txt"), 10, what="hello.txt listed")
            log_artifacts()
            if not f:
                rb = find(dump(), desc="Refresh files")
                if rb is not None:
                    tap_node(rb, "(refresh files)")
                f, _ = wait_for(lambda ns: find(ns, text="hello.txt"), 10, what="hello.txt listed after refresh")
            if f:
                ns = dump()
                row = find(ns, text="hello.txt")
                saved = [n for n in ns if n.text == "Saved" and abs(n.cy - row.cy) < 30]
                if saved:
                    log("  hello.txt is already saved on the phone (earlier take): opening it")
                else:
                    time.sleep(0.8)
                    tap_node(row, "(download hello.txt)")
                    saved, _ = wait_for(lambda ns: find(ns, text="Saved"), 20, what="download saved")
                    if not saved:
                        SKIPPED.append("f. download state 'Saved' not seen")
                    time.sleep(1.5)
                if saved:
                    # a saved .txt opens in the app's own text viewer: show the content, then close it
                    if step("f1b. open hello.txt", lambda ns: find(ns, text="hello.txt"),
                            lambda ns: has(ns, contains="Hello from Harness Remote") and not has(ns, text="Artifacts"),
                            verify_timeout=6):
                        time.sleep(2.5)
                        step("f1c. close the viewer", lambda ns: find(ns, desc="Close"),
                             lambda ns: has(ns, text="Artifacts"), verify_timeout=5)
                time.sleep(1.0)
            else:
                log("  SKIP: hello.txt is not listed")
                SKIPPED.append("f. download hello.txt (not listed)")
                time.sleep(1.5)
            step("f2. close side panel", lambda ns: find(ns, desc="Close"), lambda ns: not has(ns, text="Artifacts"))
    else:
        SKIPPED.extend(["d. Bionic chat", "e. session settings", "f. artifacts download"])

    # g. Claude API (vibe) chat, in VIBE_FOLDER, model haiku
    REC.scene("vibe")
    if not is_sessions(dump()):
        step("g0. back to chat list", lambda ns: find(ns, desc="Back"), is_sessions, verify_timeout=5)
    vibe_ok = step("g1. new session", lambda ns: fab(ns, "New session"),
                   lambda ns: has(ns, text="HARNESS"), verify_timeout=6)
    if vibe_ok:
        row = scroll_into_view(lambda ns: find(ns, text="Vibe (Claude API)"), max_swipes=3)
        if row is None or not row.enabled:
            log("  SKIP: 'Vibe (Claude API)' harness not listed / not available")
            vibe_ok = False
        else:
            tap_node(row, "(pick the Claude API harness)")
            time.sleep(1.0)
            field = scroll_into_view(lambda ns: find(ns, startswith="Type a folder name"), max_swipes=8)
            if field is None:
                ns = dump()
                pf = find(ns, text="PROJECT FOLDER")
                field = next((n for n in sorted(ns, key=lambda n: n.cy)
                              if "EditText" in n.cls and pf is not None and n.cy > pf.cy), None)
            if field is not None:
                tap_node(field, "(folder field)")
                time.sleep(0.6)
                type_text(VIBE_FOLDER, per_word=False)
                time.sleep(0.5)
                ok_btn = find(dump(), desc="Open this path")
                if ok_btn is not None:
                    tap_node(ok_btn, "(open the typed folder)")
                else:
                    adb("shell", "input", "keyevent", "KEYCODE_ENTER")
                time.sleep(0.8)
                hide_keyboard()
                base = os.path.basename(VIBE_FOLDER.rstrip("\\/"))
                ok, _ = wait_for(lambda ns: find(ns, contains=VIBE_FOLDER.rstrip("\\/") + " ")
                                 or find(ns, text=f"Start in {base}"), 8, what=f"folder set to {base}")
                if not ok:
                    log("  ! could not select the demo folder; using the default folder")
                hide_keyboard()
            start_btn = scroll_into_view(lambda ns: find(ns, startswith="Start in"), max_swipes=8)
            if start_btn is None:
                log("  SKIP: 'Start in ...' button not found")
                vibe_ok = False
            else:
                wait_for(lambda ns: (lambda b: b is not None and b.enabled)(find(ns, startswith="Start in")), 10,
                         what="Start button enabled")
                vibe_ok = step("g2. start the Claude API chat", lambda ns: find(ns, startswith="Start in"),
                               is_chat, verify_timeout=20)
    if vibe_ok:
        time.sleep(1.0)
        if step("g3. open model picker", model_line, lambda ns: has(ns, text="Session settings")):
            time.sleep(1.0)
            hk = find(dump(), text="haiku")
            if hk is not None:
                tap_node(hk, "(model haiku)")
                time.sleep(1.4)
            else:
                log("  ! haiku chip not found")
                SKIPPED.append("g. pick haiku")
            step("g4. close model picker", lambda ns: find(ns, text="Done"),
                 lambda ns: not has(ns, text="Session settings"))
        ml = model_line(dump())
        log(f"  model line: {ml.text if ml else '?'}")
        t_sent = send_message(VIBE_PROMPT)
        if t_sent:
            def vibe_done(ns, seen, running, el):
                got = any(VIBE_EXPECT in n.text and "Reply with" not in n.text for n in ns)
                return got and not running

            ok = wait_reply(60, vibe_done)
            REC.fast(t_sent + 1.5, time.monotonic() - 0.5)
            if not ok:
                SKIPPED.append("g. Claude API reply (timeout)")
            time.sleep(2.5)
        else:
            SKIPPED.append("g. send Claude API message")
    else:
        SKIPPED.append("g. Claude API chat")
        time.sleep(1.0)

    # h. back home
    REC.scene("end")
    if not is_sessions(dump()):
        step("h1. back to chat list", lambda ns: find(ns, desc="Back"), is_sessions, verify_timeout=5)
    time.sleep(1.2)
    step("h2. back to computers", lambda ns: find(ns, desc="Disconnect"), is_home, verify_timeout=5)
    time.sleep(2.0)
    REC.end_scene()


def main():
    global REC
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-record", action="store_true", help="drive the app without recording")
    ap.add_argument("--dump", action="store_true", help="list elements on the current screen and exit")
    ap.add_argument("--restore-ime", action="store_true", help=f"set the keyboard back to {FALLBACK_RESTORE_IME}")
    ap.add_argument("--resync", type=float, metavar="SECONDS",
                    help="shift scenes.json by SECONDS (negative = earlier) and rebuild blur windows; no phone needed")
    a = ap.parse_args()
    if a.resync is not None:
        resync(a.resync)
        return 0

    if not ADB:
        print("adb not found (PATH or WinGet). PHONE NOT CONNECTED")
        return 2
    log(f"adb: {ADB}")
    devs = connected_devices()
    if len(devs) != 1:
        print(f"PHONE NOT CONNECTED: adb devices shows {len(devs)} device(s) {devs}; need exactly 1. "
              "Recorder not started.")
        return 2
    log(f"device: {devs[0]}  model: {sh('getprop ro.product.model').stdout.strip()}")
    wm = sh("wm size").stdout.strip().splitlines()
    m = re.search(r"(\d+)x(\d+)", wm[-1]) if wm else None
    if m:
        SCREEN["w"], SCREEN["h"] = int(m.group(1)), int(m.group(2))
    log(f"screen: {SCREEN['w']}x{SCREEN['h']}")

    if a.dump:
        ns = dump()
        kind, boxes = private_boxes(ns)
        for n in ns:
            if n.text or n.desc:
                print(n)
        print(f"screen kind: {kind}; privacy boxes: {len(boxes)}")
        return 0

    if a.restore_ime:
        IME_STATE["original"] = FALLBACK_RESTORE_IME
        return 0 if restore_ime() else 1

    if not a.no_record and not SCRCPY:
        print("scrcpy not found (PATH or WinGet)")
        return 4

    code = 0
    try:
        # Screen on, start from the launcher so the launch looks clean.
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.5)
        if re.search(r"isKeyguardShowing=true|mKeyguardShowing=true", sh("dumpsys activity activities").stdout):
            print("The phone is locked. Unlock it and rerun.")
            return 3
        if not switch_typing_ime():
            log("IME: no no-autocorrect keyboard available; typing with the current one (repair fallback)")
        if not preflight():
            return 3

        REC = Recorder(not a.no_record)
        try:
            REC.start()
        except Exception as ex:  # noqa: BLE001
            log(f"RECORDER FAILED: {ex}")
            return 4
        try:
            demo()
        except StepFailed as ex:
            log(f"ABORT: {ex}")
            code = 3
        except KeyboardInterrupt:
            log("ABORT: interrupted")
            code = 3
        finally:
            try:
                if REC.enabled:
                    time.sleep(3.5)  # padding: the end of the stream can be lost when it is cut
                REC.stop()
                REC.save()
            except Exception as ex:  # noqa: BLE001
                log(f"RECORDER FAILED while stopping: {ex}")
                code = code or 4
        log(f"done. skipped: {SKIPPED or 'nothing'}")
        return code
    finally:
        # very last step, whatever happened above
        restore_ime()
        with open(os.path.join(HERE, "record_log.txt"), "w", encoding="utf-8") as f:
            f.write("\n".join(LOG_LINES) + "\n")


if __name__ == "__main__":
    sys.exit(main())
