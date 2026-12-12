import io
import os

p = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "record_demo.py")
s = io.open(p, encoding="utf-8").read()


def rep(old, new):
    global s
    assert s.count(old) == 1, ("anchor not unique / missing", old[:70])
    s = s.replace(old, new)


# ---- IME constants + helpers
rep('''RETRIES = 5
BACKOFF = 1.2''', '''RETRIES = 5
BACKOFF = 1.2

# Keyboards without autocorrect for typing (SwiftKey rewrites adb-typed "hello.txt" as "hello. Txt").
# Approved: switch temporarily, always restore the original default in a finally block.
TYPING_IMES = ["org.fossify.keyboard/.services.SimpleKeyboardIME",
               "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"]
FALLBACK_RESTORE_IME = "com.touchtype.swiftkey/com.touchtype.KeyboardService"
IME_STATE = {"original": None, "current": None, "tried": []}''')

rep('''def keyboard_shown():''', '''def current_ime():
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


def keyboard_shown():''')

# ---- type_exact: after repair, fall back to the next keyboard and retype
rep('''    if got == text:
        log("  typed text verified after repair")
        return True
    log(f"  ! message box holds {got!r} (wanted {text!r}); continuing")
    return False''', '''    if got == text:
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
    return False''')

# ---- log the files listed in the Artifacts panel
rep('''            f, _ = wait_for(lambda ns: find(ns, text="hello.txt"), 10, what="hello.txt listed")''',
    '''            f, _ = wait_for(lambda ns: find(ns, text="hello.txt"), 10, what="hello.txt listed")
            log_artifacts()''')
rep('''def is_home(ns):''', '''def log_artifacts():
    ns = dump()
    hdr, foot = find(ns, text="Artifacts"), find(ns, text="Delete chat")
    if hdr is None:
        return
    root = find(ns, startswith="C:\\\\")
    names = [n.text for n in sorted(ns, key=lambda n: n.cy)
             if n.text and n.y1 > hdr.y2 and (foot is None or n.y2 < foot.y1) and n.x1 > hdr.x1 - 80
             and not n.text.startswith("C:\\\\") and "updated" not in n.text and n.text not in ("new", "Saved")
             and not n.text[:1].isdigit()]
    log(f"  artifacts panel: folder {root.text if root else '?'}; listed: {names}")
    if any(n.lower().startswith("hello. ") for n in names):
        log("  ! the panel lists the 'hello. Txt' file from the first take")
        SKIPPED.append("note: 'hello. Txt' visible in the Artifacts panel")


def is_home(ns):''')

# ---- main: switch before recording, restore as the very last step
rep('''    ap.add_argument("--resync", type=float, metavar="SECONDS",''', '''    ap.add_argument("--restore-ime", action="store_true", help=f"set the keyboard back to {FALLBACK_RESTORE_IME}")
    ap.add_argument("--resync", type=float, metavar="SECONDS",''')

old_tail = s[s.index('''    if not a.no_record and not SCRCPY:'''):s.index('''if __name__ == "__main__":''')]
new_tail = '''    if a.restore_ime:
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
        if not restore_ime():
            code = code or 5
        with open(os.path.join(HERE, "record_log.txt"), "w", encoding="utf-8") as f:
            f.write("\\n".join(LOG_LINES) + "\\n")


'''
s = s.replace(old_tail, new_tail)
io.open(p, "w", encoding="utf-8", newline="\n").write(s)
print("patched")
