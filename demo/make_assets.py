"""Generate the still assets for the Harness Remote demo video.

Outputs (assets/):
  bg_1920x1080.png      dark product background (gradient, dot grid, indigo glow, accent line)
  panel_sceneN.png      left-side text panels, transparent, 1000x1080 (one per scene)
  title.png             title card
  outro.png             outro card with QR code
  logo.png              logo mark on its own (handy for the README)

The scene texts live in SCENES below and are shared with edit_demo.py (it imports this module).
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "assets")
W, H = 1920, 1080

# Phone placement (shared with edit_demo.py): the phone card is centered here.
PHONE_CX, PHONE_CY = 1340, 540
PHONE_H = 1000

FONT_DIR = r"C:\Windows\Fonts"
REPO_URL = "https://github.com/rrblack/harness-remote"
REPO_LINE = "github.com/rrblack/harness-remote"

INDIGO = (99, 102, 241)       # #6366f1
INDIGO_LIGHT = (129, 140, 248)  # #818cf8
GRAY = (154, 164, 178)        # #9aa4b2
WHITE = (255, 255, 255)
TOP = (5, 6, 10)              # #05060a
BOTTOM = (11, 15, 26)         # #0b0f1a

# id must match the scene ids that record_demo.py writes to scenes.json.
SCENES = [
    {"id": "home", "eyebrow": "Connect", "heading": "Your PC, one tap away",
     "bullets": ["Pair over your LAN or Tailscale", "Live online status, no cloud relay"]},
    {"id": "chats", "eyebrow": "Sessions", "heading": "Every chat in one list",
     "bullets": ["Bionic desktop chats", "Direct Claude API sessions"]},
    {"id": "bionic", "eyebrow": "Bionic agent", "heading": "Give your agent a task",
     "bullets": ["Type on your phone, it runs on your PC", "Tool calls and replies stream live"]},
    {"id": "settings", "eyebrow": "Control", "heading": "Model and effort, on the fly",
     "bullets": ["Session settings from the chat header", "Start a new chat with another model"]},
    {"id": "files", "eyebrow": "Artifacts", "heading": "Grab files from your PC",
     "bullets": ["Browse the chat's working folder", "Download to the phone in one tap"]},
    {"id": "vibe", "eyebrow": "Claude API", "heading": "Direct Claude sessions",
     "bullets": ["Haiku, Sonnet or Opus, switch any time", "Streamed through your own bridge"]},
    {"id": "end", "eyebrow": "Always on", "heading": "Your agents, in your pocket",
     "bullets": ["Stays connected in the background", "Notifies you when a turn finishes"]},
]


def font(kind, size):
    names = {
        "regular": ["segoeui.ttf"],
        "semibold": ["segoeui-semibold.ttf", "seguisb.ttf", "segoeuib.ttf"],
        "bold": ["segoeuib.ttf"],
    }[kind]
    for n in names:
        p = os.path.join(FONT_DIR, n)
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    sys.exit(f"font not found: {names}")


def tracked_width(draw, text, fnt, tracking):
    if not text:
        return 0
    return sum(draw.textlength(c, font=fnt) for c in text) + tracking * (len(text) - 1)


def draw_tracked(draw, xy, text, fnt, fill, tracking):
    """Draw text with extra letter spacing (px between glyphs)."""
    x, y = xy
    for c in text:
        draw.text((x, y), c, font=fnt, fill=fill)
        x += draw.textlength(c, font=fnt) + tracking


def radial_glow(w, h, cx, cy, rx, ry, color, alpha):
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    d = ((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2
    a = np.exp(-d * 2.2) * alpha
    img = np.zeros((h, w, 4), np.float32)
    img[..., 0], img[..., 1], img[..., 2] = color
    img[..., 3] = a * 255
    return Image.fromarray(img.clip(0, 255).astype(np.uint8), "RGBA")


def base_background(glow_center=(PHONE_CX, PHONE_CY), glow_alpha=0.20, dots=True, accent=True):
    # Vertical gradient #05060a -> #0b0f1a, with a little noise against banding.
    t = np.linspace(0, 1, H, dtype=np.float32)[:, None, None]
    top = np.array(TOP, np.float32)[None, None, :]
    bot = np.array(BOTTOM, np.float32)[None, None, :]
    grad = top + (bot - top) * t
    grad = np.repeat(grad, W, axis=1)
    rng = np.random.default_rng(7)
    grad += rng.normal(0, 0.6, grad.shape).astype(np.float32)
    img = Image.fromarray(grad.clip(0, 255).astype(np.uint8), "RGB").convert("RGBA")

    if dots:
        layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        step = 32
        for y in range(step // 2, H, step):
            for x in range(step // 2, W, step):
                d.ellipse((x - 1, y - 1, x + 1, y + 1), fill=(255, 255, 255, 14))
        img = Image.alpha_composite(img, layer)

    if glow_center is not None:
        gx, gy = glow_center
        img = Image.alpha_composite(img, radial_glow(W, H, gx, gy, 620, 560, INDIGO, glow_alpha))
        # a second, tighter and dimmer core keeps it soft but present
        img = Image.alpha_composite(img, radial_glow(W, H, gx, gy, 300, 380, INDIGO, glow_alpha * 0.45))

    if accent:
        # One thin accent line: horizontal hairline near the bottom that fades out at both ends.
        line = np.zeros((H, W, 4), np.uint8)
        xs = np.linspace(-1, 1, W)
        a = (np.clip(1 - np.abs(xs) ** 2.2, 0, 1) * 70).astype(np.uint8)
        y = H - 92
        line[y, :, 0], line[y, :, 1], line[y, :, 2] = INDIGO_LIGHT
        line[y, :, 3] = a
        img = Image.alpha_composite(img, Image.fromarray(line, "RGBA"))
    return img


def logo_mark(size):
    """Rounded indigo square with a lightning bolt, rendered at 4x and downsampled."""
    s = size * 4
    im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    # vertical gradient fill inside the rounded square
    grad = Image.new("RGBA", (s, s))
    gd = ImageDraw.Draw(grad)
    for y in range(s):
        k = y / (s - 1)
        c = tuple(int(INDIGO_LIGHT[i] * (1 - k) + INDIGO[i] * k * 0.85) for i in range(3))
        gd.line([(0, y), (s, y)], fill=c + (255,))
    mask = Image.new("L", (s, s), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, s - 1, s - 1), radius=int(s * 0.24), fill=255)
    im.paste(grad, (0, 0), mask)
    # bolt
    bolt = [(0.56, 0.14), (0.27, 0.56), (0.47, 0.56), (0.41, 0.86), (0.73, 0.42), (0.53, 0.42), (0.60, 0.14)]
    d.polygon([(x * s, y * s) for x, y in bolt], fill=(255, 255, 255, 255))
    return im.resize((size, size), Image.LANCZOS)


def soft_shadow(im, radius=18, alpha=150, offset=(0, 10)):
    a = im.split()[-1].point(lambda v: v * alpha // 255)
    pad = radius * 3
    sh = Image.new("RGBA", (im.width + pad * 2, im.height + pad * 2), (0, 0, 0, 0))
    blk = Image.new("RGBA", im.size, (0, 0, 0, 255))
    sh.paste(blk, (pad + offset[0], pad + offset[1]), a)
    return sh.filter(ImageFilter.GaussianBlur(radius)), pad


def make_panel(scene, idx):
    pw, ph = 1000, 1080
    im = Image.new("RGBA", (pw, ph), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    x0 = 150
    f_eye = font("semibold", 22)
    f_head = font("semibold", 64)
    f_bul = font("regular", 28)

    # wrap the heading to the panel width
    words, lines, cur = scene["heading"].split(), [], ""
    for wd in words:
        test = (cur + " " + wd).strip()
        if d.textlength(test, font=f_head) > pw - x0 - 90 and cur:
            lines.append(cur)
            cur = wd
        else:
            cur = test
    lines.append(cur)

    head_lh = 78
    block_h = 30 + 26 + len(lines) * head_lh + 34 + 2 * 50
    y = (ph - block_h) // 2 - 10

    eyebrow = f"{idx:02d}   " + scene["eyebrow"].upper()
    # small indigo tick before the eyebrow
    d.rounded_rectangle((x0, y + 12, x0 + 28, y + 15), radius=2, fill=INDIGO_LIGHT + (255,))
    draw_tracked(d, (x0 + 44, y), eyebrow, f_eye, INDIGO_LIGHT + (255,), 4.5)
    y += 30 + 26
    for ln in lines:
        d.text((x0 - 3, y), ln, font=f_head, fill=WHITE + (255,))
        y += head_lh
    y += 34
    for b in scene["bullets"]:
        cy = y + 21
        d.ellipse((x0, cy - 4, x0 + 8, cy + 4), fill=INDIGO + (255,))
        d.text((x0 + 26, y), b, font=f_bul, fill=GRAY + (255,))
        y += 50
    return im


def make_title():
    img = base_background(glow_center=(W // 2, H // 2 - 20), glow_alpha=0.16, accent=True)
    d = ImageDraw.Draw(img)
    f_t = font("bold", 110)
    f_tag = font("regular", 36)
    title = "HARNESS REMOTE"
    tr = 18
    tw = tracked_width(d, title, f_t, tr)
    logo = logo_mark(112)
    sh, pad = soft_shadow(logo, radius=16, alpha=170, offset=(0, 12))
    ly = 282
    img.alpha_composite(sh, (W // 2 - 56 - pad, ly - pad))
    img.alpha_composite(logo, (W // 2 - 56, ly))
    ty = ly + 112 + 58
    bbox = d.textbbox((0, 0), "H", font=f_t)
    draw_tracked(d, ((W - tw) / 2, ty - bbox[1]), title, f_t, WHITE + (255,), tr)
    tag = "Your AI agents, in your pocket"
    tgw = d.textlength(tag, font=f_tag)
    d.text(((W - tgw) / 2, ty + (bbox[3] - bbox[1]) + 46), tag, font=f_tag, fill=GRAY + (255,))
    # small divider between title and tagline
    cy = ty + (bbox[3] - bbox[1]) + 26
    d.rounded_rectangle((W // 2 - 24, cy, W // 2 + 24, cy + 3), radius=2, fill=INDIGO_LIGHT + (255,))
    return img.convert("RGB")


def make_outro():
    import qrcode
    from qrcode.constants import ERROR_CORRECT_M

    img = base_background(glow_center=(W // 2, H // 2), glow_alpha=0.15, accent=True)
    d = ImageDraw.Draw(img)

    qr = qrcode.QRCode(error_correction=ERROR_CORRECT_M, box_size=10, border=0)
    qr.add_data(REPO_URL)
    qr.make(fit=True)
    m = qr.get_matrix()
    n = len(m)
    mod = max(6, 300 // n)
    qs = n * mod
    tile_pad = 34
    tile_sz = qs + tile_pad * 2
    tile = Image.new("RGBA", (tile_sz, tile_sz), (0, 0, 0, 0))
    td = ImageDraw.Draw(tile)
    td.rounded_rectangle((0, 0, tile_sz - 1, tile_sz - 1), radius=28, fill=(17, 21, 34, 255),
                         outline=(42, 49, 66, 255), width=2)
    for r, row in enumerate(m):
        for c, v in enumerate(row):
            if v:
                x, y = tile_pad + c * mod, tile_pad + r * mod
                td.rectangle((x, y, x + mod - 1, y + mod - 1), fill=(255, 255, 255, 255))

    # layout: text block on the left, QR tile on the right, centered as a group
    f_eye = font("semibold", 22)
    f_h = font("semibold", 84)
    f_repo = font("regular", 34)
    f_small = font("regular", 24)
    heading = "Get it on GitHub"
    hw = d.textlength(heading, font=f_h)
    repo_w = d.textlength(REPO_LINE, font=f_repo)
    text_w = max(hw, repo_w + 46)
    gap = 110
    total = text_w + gap + tile_sz
    x0 = int((W - total) / 2)
    ty = H // 2 - 130

    logo = logo_mark(64)
    img.alpha_composite(logo, (x0, ty - 92))
    draw_tracked(d, (x0 + 84, ty - 76), "HARNESS REMOTE", f_eye, INDIGO_LIGHT + (255,), 5)
    d.text((x0 - 4, ty - 8), heading, font=f_h, fill=WHITE + (255,))
    ry = ty + 118
    # tiny "link" chip + repo line
    d.rounded_rectangle((x0, ry + 8, x0 + 30, ry + 38), radius=8, outline=INDIGO_LIGHT + (255,), width=2)
    d.text((x0 + 8, ry + 4), "\u2197", font=font("semibold", 24), fill=INDIGO_LIGHT + (255,))
    d.text((x0 + 46, ry), REPO_LINE, font=f_repo, fill=GRAY + (255,))
    d.text((x0, ry + 74), "Open source  \u00b7  Android  \u00b7  your bridge, your PC",
           font=f_small, fill=(110, 119, 135, 255))

    qx = x0 + int(text_w) + gap
    qy = H // 2 - tile_sz // 2 - 10
    sh, pad = soft_shadow(tile, radius=22, alpha=160, offset=(0, 14))
    img.alpha_composite(sh, (qx - pad, qy - pad))
    img.alpha_composite(tile, (qx, qy))
    cap = "Scan to open the repo"
    cw = d.textlength(cap, font=f_small)
    d.text((qx + (tile_sz - cw) / 2, qy + tile_sz + 22), cap, font=f_small, fill=(110, 119, 135, 255))
    return img.convert("RGB")


def main():
    os.makedirs(ASSETS, exist_ok=True)
    bg = base_background().convert("RGB")
    bg.save(os.path.join(ASSETS, "bg_1920x1080.png"))
    for i, sc in enumerate(SCENES, 1):
        make_panel(sc, i).save(os.path.join(ASSETS, f"panel_scene{i}.png"))
    make_title().save(os.path.join(ASSETS, "title.png"))
    make_outro().save(os.path.join(ASSETS, "outro.png"))
    logo_mark(256).save(os.path.join(ASSETS, "logo.png"))
    for f in sorted(os.listdir(ASSETS)):
        p = os.path.join(ASSETS, f)
        print(f"  assets/{f:24s} {os.path.getsize(p) / 1024:8.1f} KB")


if __name__ == "__main__":
    main()
