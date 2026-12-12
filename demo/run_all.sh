#!/usr/bin/env bash
# Harness Remote demo: assets -> music -> record (phone) -> edit -> summary.
#   bash run_all.sh                 full pipeline
#   SKIP_RECORD=1 bash run_all.sh   re-edit the existing raw_phone.mp4 + scenes.json
#   PREVIEW=1 bash run_all.sh       fast, lower quality edit
set -u
cd "$(dirname "$0")"

echo "== 1/4 assets"
py -3 make_assets.py || { echo "make_assets.py failed"; exit 1; }

echo "== 2/4 music"
py -3 make_music.py || { echo "make_music.py failed"; exit 1; }

echo "== 3/4 record"
if [ "${SKIP_RECORD:-0}" = "1" ]; then
  echo "SKIP_RECORD=1: using the existing raw_phone.mp4 + scenes.json"
else
  py -3 record_demo.py
  rc=$?
  if [ $rc -eq 2 ]; then
    echo "PHONE NOT CONNECTED: assets and music are ready; connect the phone and rerun."
    exit 2
  elif [ $rc -ne 0 ]; then
    echo "record_demo.py failed (exit $rc); see record_log.txt. Not editing a broken take."
    exit $rc
  fi
fi

echo "== 4/4 edit"
if [ ! -f raw_phone.mp4 ] || [ ! -f scenes.json ]; then
  echo "raw_phone.mp4 / scenes.json missing"; exit 1
fi
EXTRA=""
[ "${PREVIEW:-0}" = "1" ] && EXTRA="--preview"
py -3 edit_demo.py $EXTRA || { echo "edit_demo.py failed"; exit 1; }

echo "== summary"
ffprobe -v error -show_entries stream=codec_name,width,height,pix_fmt,r_frame_rate,sample_rate,channels \
  -show_entries format=duration,size,bit_rate -of default=noprint_wrappers=1 demo.mp4
for f in assets/* music.wav raw_phone.mp4 scenes.json record_log.txt demo.mp4; do
  [ -e "$f" ] && printf "  %-28s %10s bytes\n" "$f" "$(stat -c %s "$f")"
done
size=$(stat -c %s demo.mp4)
if [ "$size" -lt 41943040 ]; then echo "demo.mp4 is under 40 MB"; else echo "WARNING: demo.mp4 is over 40 MB"; fi
py -3 -c "import json;d=json.load(open('scenes.json'));print('skipped during recording:', d.get('skipped') or 'nothing')"
