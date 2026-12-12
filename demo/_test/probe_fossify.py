"""Probe (nothing created or sent): does Fossify keep adb-typed text exact? Title field, cleared, then Cancel.
Restores SwiftKey in a finally block."""
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import record_demo as r  # noqa: E402

FOSSIFY = "org.fossify.keyboard/.services.SimpleKeyboardIME"
SWIFTKEY = "com.touchtype.swiftkey/com.touchtype.KeyboardService"
r.SCREEN["w"], r.SCREEN["h"] = 1080, 2424
SAMPLES = [r.BIONIC_PROMPT, r.VIBE_PROMPT, r.VIBE_FOLDER]


def read(lbl_cy):
    ns = r.dump()
    eds = [n for n in ns if "EditText" in n.cls and n.text and not n.text.startswith("Type a folder")]
    return eds[-1].text if eds else None


try:
    print("set:", r.sh(f"ime set {FOSSIFY}").stdout.strip())
    print("default now:", r.sh("settings get secure default_input_method").stdout.strip())
    assert r.go_home()
    r.step("open PC", lambda ns: r.find(ns, text="online"), r.is_sessions, required=True, verify_timeout=10)
    r.wait_for(lambda ns: r.has(ns, startswith="Connected"), 15)
    r.step("new session", lambda ns: r.fab(ns, "New session"), lambda ns: r.has(ns, text="HARNESS"), verify_timeout=6)
    r.tap_node(r.scroll_into_view(lambda ns: r.find(ns, text="Vibe (Claude API)"), max_swipes=3))
    time.sleep(0.8)
    lbl = r.scroll_into_view(lambda ns: r.find(ns, text="TITLE (OPTIONAL)"), max_swipes=8)
    ns = r.dump()
    field = next((n for n in sorted(ns, key=lambda n: n.cy) if "EditText" in n.cls and n.cy > lbl.cy), None)
    r.tap_node(field)
    time.sleep(0.8)
    print("keyboard shown:", r.keyboard_shown())
    for smp in SAMPLES:
        r.type_text(smp)
        time.sleep(0.6)
        got = read(lbl.cy)
        print("EXACT" if got == smp else "CHANGED", repr(got))
        r.sh("input keyevent KEYCODE_MOVE_END")
        for _ in range(3):
            r.sh("input keyevent " + " ".join(["KEYCODE_DEL"] * 40))
        time.sleep(0.4)
    r.hide_keyboard()
    c = r.scroll_into_view(lambda ns: r.find(ns, text="Cancel"), max_swipes=6)
    r.tap_node(c, "(cancel)")
    time.sleep(1.5)
    print("home:", r.go_home())
finally:
    r.sh(f"ime set {SWIFTKEY}")
    print("restored default:", r.sh("settings get secure default_input_method").stdout.strip())
