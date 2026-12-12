"""Edit raw_phone.mp4 + scenes.json + assets/ + music.wav into demo.mp4 (ffmpeg).

Per scene: 1920x1080 = bg + phone (rounded corners, thin #2a3142 frame, soft shadow) on the right with a
slow 1.00 -> 1.035 zoom, + that scene's text panel on the left (0.35 s fade/slide in). Waits marked as
"fast" in scenes.json are sped up (a small "N x speed" chip shows on the panel), long scenes are capped.
Privacy blur windows from scenes.json are applied to the phone video first.
Title card (2.8 s, fade in) first, outro (3.5 s) last, 0.4 s crossfades, music at -16 dB (see --music-mode).
Output: H.264 yuv420p 30 fps CRF 21, AAC 192k, +faststart, kept under 40 MB.

Usage: py -3 edit_demo.py [--raw raw_phone.mp4] [--scenes scenes.json] [--out demo.mp4] [--preview]
"""
import argparse
import json
import os
import shutil
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFilter

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import make_assets as A  # noqa: E402  (scene texts, phone placement, fonts)

FPS = 30
XFADE = 0.4
TITLE_DUR = 2.8
OUTRO_DUR = 3.5
PANEL_FADE = 0.35
ZOOM_TO = 1.035
MAX_BYTES = 40 * 1024 * 1024
FRAME_COLOR = (42, 49, 66, 255)  # #2a3142
FRAME_W = 3

# Output length per scene (seconds) after speeding up waits; longer scenes get a uniform speed-up (<= 2.5x).
SCENE_CAP = {"home": 4.5, "chats": 4.5, "bionic": 18.0, "settings": 5.0, "files": 9.0, "vibe": 15.0, "end": 4.5}
SCENE_MIN = 2.6
CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


def run(cmd, what):
    print(f"  ffmpeg: {what}", flush=True)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace",
                       creationflags=CREATE_NO_WINDOW)
    if r.returncode != 0:
        print(" ".join(f'"{c}"' if " " in c else c for c in cmd))
        print(r.stderr[-4000:])
        sys.exit(f"ffmpeg failed: {what}")
    return r


def probe(path):
    r = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                        "stream=width,height:format=duration", "-of", "json", path],
                       capture_output=True, text=True, creationflags=CREATE_NO_WINDOW)
    j = json.loads(r.stdout)
    s = j["streams"][0]
    return int(s["width"]), int(s["height"]), float(j["format"]["duration"])


# ----------------------------------------------------------------- generated overlays
def phone_geometry(vw, vh):
    ph = A.PHONE_H
    pw = int(round(ph * vw / vh / 2)) * 2
    radius = int(pw * 0.085)
    return pw, ph, radius


def make_phone_overlays(build, vw, vh):
    """Rounded-corner mask for the phone video and the card (shadow + frame) it sits in."""
    pw, ph, r = phone_geometry(vw, vh)
    ss = 4
    m = Image.new("L", (pw * ss, ph * ss), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, pw * ss - 1, ph * ss - 1), radius=r * ss, fill=255)
    m = m.resize((pw, ph), Image.LANCZOS)
    m.save(os.path.join(build, "phone_mask.png"))

    pad = 60
    cw, ch = pw + 2 * FRAME_W + 2 * pad, ph + 2 * FRAME_W + 2 * pad
    card = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    # soft drop shadow + faint indigo halo
    sh = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle((pad, pad + 14, cw - pad, ch - pad + 14), radius=r + FRAME_W,
                                         fill=(0, 0, 0, 190))
    card = Image.alpha_composite(card, sh.filter(ImageFilter.GaussianBlur(26)))
    halo = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    ImageDraw.Draw(halo).rounded_rectangle((pad - 6, pad - 6, cw - pad + 6, ch - pad + 6), radius=r + 10,
                                           outline=A.INDIGO + (60,), width=6)
    card = Image.alpha_composite(card, halo.filter(ImageFilter.GaussianBlur(14)))
    # frame ring (supersampled for smooth corners)
    ring = Image.new("RGBA", (cw * ss, ch * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(ring)
    d.rounded_rectangle((pad * ss, pad * ss, (cw - pad) * ss - 1, (ch - pad) * ss - 1),
                        radius=(r + FRAME_W) * ss, fill=FRAME_COLOR)
    d.rounded_rectangle(((pad + FRAME_W) * ss, (pad + FRAME_W) * ss, (cw - pad - FRAME_W) * ss - 1,
                         (ch - pad - FRAME_W) * ss - 1), radius=r * ss, fill=(5, 6, 10, 255))
    card = Image.alpha_composite(card, ring.resize((cw, ch), Image.LANCZOS))
    card.save(os.path.join(build, "phone_card.png"))
    return {"pw": pw, "ph": ph, "cw": cw, "ch": ch, "inset": pad + FRAME_W}


def make_speed_chip(build, speed):
    path = os.path.join(build, f"chip_{speed}x.png")
    if os.path.exists(path):
        return path
    ss = 3
    f = A.font("semibold", 22 * ss)
    label = f"{speed}\u00d7 speed"
    tw = int(ImageDraw.Draw(Image.new("RGBA", (1, 1))).textlength(label, font=f))
    w, h = tw + 74 * ss, 44 * ss
    im = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((0, 0, w - 1, h - 1), radius=h // 2, fill=(17, 21, 34, 235),
                        outline=A.INDIGO_LIGHT + (150,), width=2 * ss)
    # fast-forward glyph (two triangles)
    x0, cy, s = 18 * ss, h // 2, 8 * ss
    for k in range(2):
        x = x0 + k * 11 * ss
        d.polygon([(x, cy - s), (x + 12 * ss, cy), (x, cy + s)], fill=A.INDIGO_LIGHT + (255,))
    d.text((52 * ss, h // 2), label, font=f, fill=(230, 233, 240, 255), anchor="lm")
    im.resize((w // ss, h // ss), Image.LANCZOS).save(path)
    return path


def make_blur_mask(build, idx, boxes, screen, vw, vh):
    sx, sy = vw / screen[0], vh / screen[1]
    m = Image.new("L", (vw, vh), 0)
    d = ImageDraw.Draw(m)
    for x1, y1, x2, y2 in boxes:
        d.rounded_rectangle((x1 * sx - 10, y1 * sy - 8, x2 * sx + 10, y2 * sy + 8), radius=14, fill=255)
    m = m.filter(ImageFilter.GaussianBlur(4))
    p = os.path.join(build, f"blur_mask_{idx}.png")
    m.save(p)
    return p


# ----------------------------------------------------------------- timing
def detect_freezes(raw):
    """Static stretches of the phone video (the UI waiting on slow uiautomator dumps): [[a, b], ...]."""
    r = subprocess.run(["ffmpeg", "-hide_banner", "-i", raw, "-an", "-vf",
                        "scale=540:-2,freezedetect=n=-55dB:d=1.3", "-f", "null", "-"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       creationflags=CREATE_NO_WINDOW)
    out, start = [], None
    for ln in r.stderr.splitlines():
        if "freeze_start:" in ln:
            start = float(ln.split("freeze_start:")[1].split()[0])
        elif "freeze_end:" in ln and start is not None:
            out.append([start, float(ln.split("freeze_end:")[1].split()[0])])
            start = None
    if start is not None:
        out.append([start, 1e9])
    return out


def plan_segments(sc, freezes=()):
    """[(a, b, speed, kind)] covering the scene, relative to scene start. kind: normal | fast | freeze."""
    s0, s1 = sc["start"], sc["end"]
    marks = []
    for a, b in sc.get("fast", []):
        a, b = max(a, s0), min(b, s1)
        if b - a >= 1.0:
            L = b - a
            target = min(4.0, max(1.2, L * 0.12))
            marks.append([a, b, max(1.0, min(20.0, L / target)), "fast"])
    for a, b in freezes:
        a, b = max(a + 0.25, s0), min(b - 0.1, s1)      # keep the moment the screen settles
        if b - a < 1.3 or any(not (b <= fa or a >= fb) for fa, fb, _, _ in marks):
            continue
        L = b - a
        target = min(1.8, 1.0 + 0.2 * (L - 1.0))
        marks.append([a, b, L / target, "freeze"])
    marks.sort()
    segs, t = [], s0
    for a, b, sp, kind in marks:
        if a < t:
            continue
        if a > t:
            segs.append([t - s0, a - s0, 1.0, "normal"])
        segs.append([a - s0, b - s0, sp, kind])
        t = b
    if s1 > t:
        segs.append([t - s0, s1 - s0, 1.0, "normal"])
    out_len = sum((b - a) / sp for a, b, sp, _ in segs)
    cap = SCENE_CAP.get(sc["id"], 8.0)
    if out_len > cap:
        u = min(out_len / cap, 2.5)
        segs = [[a, b, sp * u, k] for a, b, sp, k in segs]
    return segs


def round_speed(sp):
    return int(round(sp)) if sp >= 1.5 else 1


# ----------------------------------------------------------------- clips
def enc_args(preview):
    if preview:
        return ["-c:v", "libx264", "-preset", "ultrafast", "-crf", "20", "-pix_fmt", "yuv420p"]
    return ["-c:v", "libx264", "-preset", "medium", "-crf", "14", "-pix_fmt", "yuv420p"]


def render_scene(i, sc, panel_png, raw, geo, blur, build, preview, vw, vh, screen, freezes=()):
    segs = plan_segments(sc, freezes)
    dur_in = sc["end"] - sc["start"]
    out_len = sum((b - a) / sp for a, b, sp, _ in segs)
    hold = max(0.0, SCENE_MIN - out_len)
    D = out_len + hold
    out = os.path.join(build, f"scene_{i:02d}_{sc['id']}.mp4")

    inputs = ["-ss", f"{sc['start']:.3f}", "-t", f"{dur_in + 0.05:.3f}", "-i", raw,
              "-loop", "1", "-t", f"{D + 0.5:.3f}", "-i", os.path.join(A.ASSETS, "bg_1920x1080.png"),
              "-loop", "1", "-t", f"{D + 0.5:.3f}", "-i", os.path.join(build, "phone_mask.png"),
              "-loop", "1", "-t", f"{D + 0.5:.3f}", "-i", os.path.join(build, "phone_card.png"),
              "-loop", "1", "-t", f"{D + 0.5:.3f}", "-i", panel_png]
    n_in = 5
    fc = []
    # 1) privacy blur on the raw phone frames (timeline = seconds since scene start)
    wins = [w for w in blur if w["end"] > sc["start"] and w["start"] < sc["end"]]
    cur = "[0:v]"
    fc.append(f"{cur}fps={FPS},setpts=PTS-STARTPTS,format=yuv420p[raw0]")
    cur = "[raw0]"
    if wins:
        fc.append(f"{cur}split=2[rb][rs]")
        fc.append(f"[rs]boxblur=luma_radius=26:luma_power=3:chroma_radius=13:chroma_power=3,"
                  f"split={len(wins)}" + "".join(f"[bl{k}]" for k in range(len(wins))))
        cur = "[rb]"
        for k, w in enumerate(wins):
            mp = make_blur_mask(build, f"{i}_{k}", w["boxes"], screen, vw, vh)
            inputs += ["-loop", "1", "-t", f"{dur_in + 0.5:.3f}", "-i", mp]
            a, b = max(0.0, w["start"] - sc["start"]), w["end"] - sc["start"]
            fc.append(f"[{n_in}:v]format=gray[bm{k}]")
            fc.append(f"[bl{k}][bm{k}]alphamerge[ba{k}]")
            fc.append(f"{cur}[ba{k}]overlay=0:0:shortest=1:enable='between(t,{a:.3f},{b:.3f})'[rw{k}]")
            cur = f"[rw{k}]"
            n_in += 1
    # 2) speed segments
    fc.append(f"{cur}split={len(segs)}" + "".join(f"[sg{k}]" for k in range(len(segs))))
    parts = []
    for k, (a, b, sp, _kind) in enumerate(segs):
        fc.append(f"[sg{k}]trim=start={a:.3f}:end={b:.3f},setpts=(PTS-STARTPTS)/{sp:.4f},fps={FPS}[sp{k}]")
        parts.append(f"[sp{k}]")
    fc.append("".join(parts) + f"concat=n={len(parts)}:v=1:a=0,"
              f"tpad=stop_mode=clone:stop_duration={hold + 0.5:.3f},trim=duration={D:.3f},setpts=PTS-STARTPTS[ph]")
    # 3) phone: scale, round corners, into the card, slow zoom
    pw, ph = geo["pw"], geo["ph"]
    fc.append(f"[ph]scale={pw}:{ph}:flags=lanczos,format=rgba[phs]")
    fc.append("[2:v]format=gray[pm]")
    fc.append("[phs][pm]alphamerge[phr]")
    fc.append(f"[3:v]format=rgba[card]")
    fc.append(f"[card][phr]overlay={geo['inset']}:{geo['inset']}:shortest=1[cardv]")
    cw, ch = geo["cw"], geo["ch"]
    z = f"(1+{ZOOM_TO - 1:.4f}*min(t/{D:.3f},1))"
    fc.append(f"[cardv]scale=w='trunc({cw}*{z}/2)*2':h='trunc({ch}*{z}/2)*2':eval=frame:flags=bicubic[cardz]")
    fc.append(f"[1:v]format=rgba[bg]")
    fc.append(f"[bg][cardz]overlay=x='{A.PHONE_CX}-w/2':y='{A.PHONE_CY}-h/2':eval=frame:shortest=1[base]")
    # 4) text panel: fade + small slide up
    fc.append(f"[4:v]format=rgba,fade=t=in:st=0.12:d={PANEL_FADE}:alpha=1[pnl]")
    fc.append(f"[base][pnl]overlay=x=0:y='18*max(0,1-t/0.6)':eval=frame:shortest=1[v0]")
    last = "[v0]"
    # 5) speed chips over the panel during sped-up parts
    t_out = 0.0
    chips = 0
    for a, b, sp, kind in segs:
        seg_out = (b - a) / sp
        if kind == "fast" and round_speed(sp) >= 2 and seg_out > 0.6:
            cp = make_speed_chip(build, round_speed(sp))
            inputs += ["-loop", "1", "-t", f"{D + 0.5:.3f}", "-i", cp]
            fc.append(f"[{n_in}:v]format=rgba,fade=t=in:st={t_out:.3f}:d=0.2:alpha=1,"
                      f"fade=t=out:st={max(t_out, t_out + seg_out - 0.25):.3f}:d=0.2:alpha=1[chip{chips}]")
            fc.append(f"{last}[chip{chips}]overlay=x=150:y=790:shortest=1:"
                      f"enable='between(t,{t_out:.3f},{t_out + seg_out:.3f})'[vc{chips}]")
            last = f"[vc{chips}]"
            n_in += 1
            chips += 1
        t_out += seg_out
    fc.append(f"{last}format=yuv420p,setsar=1[out]")

    cmd = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *inputs, "-filter_complex", ";".join(fc),
           "-map", "[out]", "-an", "-r", str(FPS), "-t", f"{D:.3f}", *enc_args(preview), out]
    seg_txt = ", ".join(f"{b - a:.1f}s@{sp:.1f}x{'' if k == 'normal' else ' ' + k}" for a, b, sp, k in segs)
    run(cmd, f"scene {i} '{sc['id']}' {dur_in:.1f}s -> {D:.1f}s ({seg_txt}; {len(wins)} blur windows)")
    return out, D


def render_card(png, dur, out, preview, fade_in=0.0, fade_out=0.0):
    vf = [f"fps={FPS}", "format=yuv420p"]
    if fade_in:
        vf.append(f"fade=t=in:st=0:d={fade_in}")
    if fade_out:
        vf.append(f"fade=t=out:st={dur - fade_out:.3f}:d={fade_out}")
    run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-loop", "1", "-t", f"{dur:.3f}", "-i", png,
         "-vf", ",".join(vf), "-an", "-r", str(FPS), *enc_args(preview), out], f"card {os.path.basename(png)}")
    return out, dur


def music_gain_db(music, mode, db):
    if mode == "gain":
        return db
    # mode "lufs": bring the music's integrated loudness to `db` LUFS (linear gain, no dynamics).
    r = subprocess.run(["ffmpeg", "-hide_banner", "-i", music, "-af", "ebur128", "-f", "null", "-"],
                       capture_output=True, text=True, creationflags=CREATE_NO_WINDOW)
    integ = None
    for ln in r.stderr.splitlines():
        ln = ln.strip()
        if ln.startswith("I:") and "LUFS" in ln:
            integ = float(ln.split()[1])
    if integ is None:
        return 0.0
    return round(db - integ, 2)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw", default=os.path.join(HERE, "raw_phone.mp4"))
    ap.add_argument("--scenes", default=os.path.join(HERE, "scenes.json"))
    ap.add_argument("--music", default=os.path.join(HERE, "music.wav"))
    ap.add_argument("--out", default=os.path.join(HERE, "demo.mp4"))
    ap.add_argument("--build", default=os.path.join(HERE, "build"))
    ap.add_argument("--music-mode", choices=["lufs", "gain"], default="lufs",
                    help="lufs: music at --music-db LUFS integrated (default); gain: plain volume change in dB")
    ap.add_argument("--music-db", type=float, default=-16.0)
    ap.add_argument("--preview", action="store_true", help="fast, lower quality encode")
    ap.add_argument("--keep-build", action="store_true")
    ap.add_argument("--no-freeze-cut", action="store_true", help="do not compress static stretches")
    a = ap.parse_args()

    for p in (a.raw, a.scenes, a.music):
        if not os.path.exists(p):
            sys.exit(f"missing input: {p}")
    if not os.path.exists(os.path.join(A.ASSETS, "panel_scene1.png")):
        A.main()
    os.makedirs(a.build, exist_ok=True)

    meta = json.load(open(a.scenes, encoding="utf-8"))
    vw, vh, vdur = probe(a.raw)
    screen = meta.get("screen") or [vw, vh]
    print(f"raw: {vw}x{vh} {vdur:.1f}s; scenes.json: {len(meta['scenes'])} scenes, "
          f"{len(meta.get('blur', []))} blur windows")
    geo = make_phone_overlays(a.build, vw, vh)
    freezes = [] if a.no_freeze_cut else detect_freezes(a.raw)
    print(f"static stretches found: {len(freezes)} (compressed inside scenes)")
    by_id = {s["id"]: s for s in meta["scenes"]}

    clips = [render_card(os.path.join(A.ASSETS, "title.png"), TITLE_DUR, os.path.join(a.build, "c00_title.mp4"),
                         a.preview, fade_in=0.8)]
    used = []
    for idx, sdef in enumerate(A.SCENES, 1):
        sc = by_id.get(sdef["id"])
        if not sc or sc["end"] - sc["start"] < 0.8:
            print(f"  (scene '{sdef['id']}' not in scenes.json: skipped)")
            continue
        panel = os.path.join(A.ASSETS, f"panel_scene{idx}.png")
        clips.append(render_scene(idx, sc, panel, a.raw, geo, meta.get("blur", []), a.build, a.preview,
                                  vw, vh, screen, freezes))
        used.append(sdef["id"])
    if not used:
        sys.exit("no usable scenes in scenes.json")
    clips.append(render_card(os.path.join(A.ASSETS, "outro.png"), OUTRO_DUR,
                             os.path.join(a.build, "c99_outro.mp4"), a.preview, fade_out=0.9))

    # crossfade chain
    inputs, fc = [], []
    for p, _ in clips:
        inputs += ["-i", p]
    for k in range(len(clips)):
        fc.append(f"[{k}:v]settb=AVTB,fps={FPS},format=yuv420p[c{k}]")
    acc = clips[0][1]
    last = "[c0]"
    for k in range(1, len(clips)):
        off = acc - XFADE
        fc.append(f"{last}[c{k}]xfade=transition=fade:duration={XFADE}:offset={off:.3f}[x{k}]")
        last = f"[x{k}]"
        acc = off + clips[k][1]
    total = acc
    gain = music_gain_db(a.music, a.music_mode, a.music_db)
    m_idx = len(clips)
    inputs += ["-i", a.music]
    fc.append(f"[{m_idx}:a]atrim=0:{total:.3f},asetpts=PTS-STARTPTS,volume={gain}dB,"
              f"afade=t=in:st=0:d=1.0,afade=t=out:st={max(0, total - 3.0):.3f}:d=3.0,"
              f"alimiter=limit=0.89:level=false[aout]")
    fc.append(f"{last}format=yuv420p[vout]")

    crf = 21
    while True:
        tmp = a.out + ".tmp.mp4"
        cmd = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *inputs, "-filter_complex", ";".join(fc),
               "-map", "[vout]", "-map", "[aout]", "-c:v", "libx264", "-preset", "veryfast" if a.preview else "slow",
               "-crf", str(crf), "-pix_fmt", "yuv420p", "-r", str(FPS), "-profile:v", "high",
               "-c:a", "aac", "-b:a", "192k", "-ar", "44100", "-movflags", "+faststart", "-t", f"{total:.3f}", tmp]
        run(cmd, f"final mix: {len(clips)} clips, {total:.1f}s, CRF {crf}, music {gain:+.1f} dB ({a.music_mode})")
        size = os.path.getsize(tmp)
        if size <= MAX_BYTES or crf >= 30:
            os.replace(tmp, a.out)
            break
        print(f"  {size / 1e6:.1f} MB is over 40 MB, re-encoding with CRF {crf + 2}")
        crf += 2

    if not a.keep_build:
        shutil.rmtree(a.build, ignore_errors=True)
    print(f"demo: {a.out}  {os.path.getsize(a.out) / 1e6:.2f} MB  {total:.1f}s  scenes: {', '.join(used)}")


if __name__ == "__main__":
    main()
