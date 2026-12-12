# HANDOFF: finish the Harness Remote demo video (edit only)

You are finishing a product demo video. The phone footage is ALREADY RECORDED and verified.
Your ONLY job is the final edit + delivery. Do NOT re-record, do NOT touch the phone, the
bridge, or any git repo unless told to at the very end.

## 1. What exists (all under this folder: C:\Users\Kyle\Documents\Claude Projects\Remote Access App\demo)

| file | what it is |
|---|---|
| `raw_phone.mp4` | THE FOOTAGE. 180.0s, 1080x2424 portrait, VFR (scrcpy, ~12fps average). Verified clean content: app home (PC online) -> chat list -> NEW Bionic chat, exact prompt "Create a file called hello.txt in this folder. Content: Hello from Harness Remote", agent reply -> model/effort settings dialog -> side panel with hello.txt + download -> NEW Claude API (vibe/haiku) chat, exact prompt+reply -> back to home. Nothing private was captured except rows that the blur windows cover. |
| `scenes.json` | Scene markers + fast intervals + 9 privacy blur windows. Format: scenes[{id,start,end,fast:[[a,b],...]}], blur[{start,end,kind,boxes:[[x1,y1,x2,y2]...]}] in RAW 1080x2424 pixel space. Scenes in order: launch(0.77-6.57, SKIP), home(6.57-12.03), chats(12.03-22.23), bionic(22.23-62.07), settings(62.07-70.50), files(70.50-92.72), vibe(92.72-170.33), end(170.33-179.98). |
| `make_assets.py` | Deterministic asset generator (PIL/numpy). Runs: `py -3 make_assets.py`. Produces assets/: bg_1920x1080.png, title.png, outro.png (QR to https://github.com/rrblack/harness-remote), logo.png, panel_scene1..7.png (LEFT-aligned panels; the SCENES text list is at the top of the file). Fonts: C:\Windows\Fonts (segoeuib.ttf / seguisb.ttf). |
| `make_music.py` | Deterministic music bed. `py -3 make_music.py` -> music.wav (100s, 44.1k stereo, ~-16 LUFS, tasteful lo-fi). |
| `music.wav` | The rendered music (already exists; regenerate if missing). |
| `edit_demo.py` | OLD editor. WORKS for most scenes BUT contains a FATAL BUG (below) and the wrong visual style. Use it only as a reference for the blur-mask + phone-card approach. Do NOT copy its speed-segment graph. |
| `record_demo.py` | Phone driver (uiautomator + scrcpy). NOT NEEDED for this task. Reference only. |
| `record_log.txt` | What the phone did, with timestamps. Reference for sanity checks. |
| `assets/`, `build/`, `_test/` | Generated artifacts. build/ can be wiped and regenerated. |

## 2. ABSOLUTE RULES (the user rejected the last video because of these)

1. NO CONTINUOUS ZOOM. The previous edit scaled the phone 1.00->1.035 over each whole scene
   and the user saw "the phone gets larger every single frame". The phone must be PERFECTLY
   STEADY for the whole scene. A one-shot punch-in at scene start (scale 1.05->1.0 over
   ~0.4s, implemented as a crossfade between a pre-scaled copy and the 1.0 copy) is allowed.
   Never a per-frame growing scale across a scene.
2. DYNAMIC LAYOUTS. The user wants "a dynamic video that showcases screens". Per-scene plan:
   - home: phone RIGHT, text panel LEFT
   - chats: phone LEFT, text panel RIGHT (right-aligned text)
   - bionic: HERO layout - phone CENTERED, ~1060px tall, no side panel, slim caption bar
     (title + one line) at the bottom
   - settings: phone RIGHT, panel LEFT
   - files: phone LEFT, panel RIGHT
   - vibe: phone RIGHT, panel LEFT
   - end: phone LEFT, panel RIGHT (or drop it and go straight to the outro)
   Because each scene is its own clip, the 0.25s crossfade between scenes makes the phone
   appear to slide across the canvas. That is the dynamism.
3. PHONE IS THE STAR: ~1150-1180px tall in side layouts (~1060 in hero), clean rounded frame
   + soft shadow (build/phone_card.png and phone_mask.png already exist; regenerate if needed).
4. ANIMATED TEXT: eyebrow, heading, bullets slide in + fade with ~0.12s stagger at scene
   start (pre-render separate transparent PNG layers per element, overlay with short
   enable windows + y/x offset expression that settles; keep per-frame expressions SHORT).
5. Transitions: 0.25s crossfades. Title card 2.6s (text pops in 0.5s: fade + scale 0.92->1.0
   or fade + 20px rise). Outro 3.2s with QR + repo URL.
6. Privacy: apply ALL 9 blur windows from scenes.json. Blur must be applied in RAW space
   (before downscaling the phone). boxblur luma_radius~20-26 with the existing
   alphamerge+overlay mask technique (see edit_demo.py, that part is correct and works).
7. Music: mix music.wav at ~-16dB, video has no audio.

## 3. FATAL ffmpeg BUG - DO NOT REPRODUCE

The old editor builds speed segments as one filtergraph:
`[src]split=N -> per-branch trim+setpts+fps -> concat=n=N`
This DEADLOCKS on this ffmpeg build (ffmpeg 8.1 full, Windows): 2.5GB RAM, CPU frozen,
no frames, reproducible on the vibe scene (28 branches). Do NOT use split+trim+concat.

SAFE REPLACEMENT (use this):
1. Render each speed segment as its OWN ffmpeg subprocess, sequentially, with a hard
   timeout (e.g. 120s) and stderr capture:
   `ffmpeg -hide_banner -loglevel error -y -ss <start> -t <dur> -i raw_phone.mp4 -an \
    -vf "fps=30,setpts=PTS-STARTPTS/<speed>,format=yuv420p" -t <dur/speed> seg_i.mp4`
2. Concatenate the segment FILES with the concat demuxer (file list; re-encode to be safe):
   `ffmpeg -f concat -safe 0 -i list.txt -c:v libx264 -preset medium -crf 17 -pix_fmt yuv420p scene_base.mp4`
3. Second pass: apply blur windows (alphamerge + overlay with enable='between(t,a,b)') to
   scene_base.mp4.
4. Third pass: compose the 1920x1080 scene clip (bg + positioned phone + animated text).
Every ffmpeg call: check returncode, timeout, and that the output exists and is >0 bytes.

## 4. TARGET TIMING

Scene caps after compression (fast intervals compressed hard, normal content 1-1.7x,
each fast interval must keep at least 0.6s): home ~4.5s, chats ~5s, bionic ~18s,
settings ~5s, files ~10s, vibe ~16s, end ~6s. Total video ~65-70s.

## 5. OUTPUT + VERIFICATION

- demo.mp4: 1920x1080, 30fps, h264 yuv420p, CRF ~21, aac 192k, +faststart, <40MB.
- Verify: ffprobe (streams, duration, size); extract 8 frames across the timeline into a
  contact sheet; DRIFT CHECK: extract two frames 1s apart inside each scene and confirm the
  phone bounding box is pixel-identical (no growth); confirm blur regions are blurred and
  allowed text is crisp; confirm the bionic scene shows the exact prompt text and the
  hello.txt download, and the vibe scene shows the exact haiku reply.
- If you are running on THIS PC: ffmpeg is on PATH, python is `py -3`, PIL+numpy installed.
- If you are in a sandbox: the uploaded files above are everything you need; ffmpeg is
  usually preinstalled (`ffmpeg -version`).

## 6. DELIVERY (only after the video passes verification)

Repo: C:\Users\Kyle\Downloads\harness-remote (git, branch main, remote origin).
1. Copy the final video to the repo root as `demo.mp4` (or assets/demo.mp4).
2. In README.md, add near the top (after the intro/ASCII diagram, before "Why this exists"):

   ```
   ## See it in action

   [![Harness Remote demo](demo.mp4)](demo.mp4)

   Pair your PC, drive Bionic and direct Claude API sessions from your phone,
   approve actions and download artifacts.
   ```
   (match the repo's existing Markdown style; no em dashes)
3. `git add -A && git commit -m "Add demo video" && git push` (this is a demo/README
   change only: NO app version bump, NO apk rebuild).

## 7. ACCEPTANCE CRITERIA (user's words)

- "stylish and sleek, showing off like its an official demo with music, text etc"
- "a dynamic video that showcases screens"
- phone must NOT grow over time (was rejected for this)
- all prompts/replies visible in the video must be the exact intended strings
- no private chat titles or folder paths readable anywhere (blur windows)
