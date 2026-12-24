#!/usr/bin/env bash
# Checks link reading, captions and the metadata cleaner on real files.
# Needs java, ffmpeg, ffprobe and python3 with Pillow.
set -euo pipefail
cd "$(dirname "$0")/.."
W=$(mktemp -d)
P=src/com/naimat/multiface/save
javac -d "$W/c" $P/Links.java $P/Captions.java $P/Mp4Cleaner.java $P/ImageCleaner.java test/CoreTest.java
run() { java -cp "$W/c" CoreTest "$@"; }
run text

NOW=$(date +%s)
SRC=(-f lavfi -i testsrc=s=360x640:d=2 -f lavfi -i sine=d=2 -c:v libx264 -pix_fmt yuv420p -c:a aac)
TAGS=(-metadata title=SecretTitle -metadata comment=vid:SecretId -metadata location=+31.5204+074.3587/
  -metadata creation_time=2020-01-02T03:04:05Z -metadata make=SecretPhone -metadata model=SecretPhone15
  -metadata:s:v handler_name=SecretHandler)
ffmpeg -v error -y "${SRC[@]}" "${TAGS[@]}" "$W/end.mp4"
ffmpeg -v error -y "${SRC[@]}" "${TAGS[@]}" -movflags +faststart+use_metadata_tags "$W/start.mp4"
ffmpeg -v error -y "${SRC[@]}" "${TAGS[@]}" -movflags +frag_keyframe+empty_moov "$W/fragment.mp4"
ffmpeg -v error -y "${SRC[@]}" "${TAGS[@]}" -movflags use_metadata_tags "$W/phone.mov"
# A box of its own and a tail, as some sites add.
python3 - "$W/start.mp4" <<'EOF'
import sys, struct
b = b"SecretBox" * 9
open(sys.argv[1], "ab").write(struct.pack(">I", len(b) + 24) + b"uuid" + b"Secret0123456789" + b)
EOF
for f in end.mp4 start.mp4 fragment.mp4 phone.mov; do
  before=$(ffmpeg -v error -i "$W/$f" -map 0 -f md5 -)
  run mp4 "$W/$f" "$NOW"
  [ "$before" = "$(ffmpeg -v error -i "$W/$f" -map 0 -f md5 -)" ] && echo "ok   $f: picture and sound are the same"
  if grep -qa Secret "$W/$f"; then echo "FAIL $f still tells its source"; exit 1; fi
  ffprobe -v error -show_format -show_streams "$W/$f" | grep "TAG:" | sort -u
  if ffprobe -v error -show_format -show_streams "$W/$f" | grep -qE "TAG:(location|title|comment|make|model)|2020-01"; then exit 1; fi
done

python3 - "$W" <<'EOF'
import sys
from PIL import Image, PngImagePlugin
w = sys.argv[1]
im = Image.effect_noise((320, 200), 60).convert("RGB")
x = Image.Exif(); x[0x010F] = "SecretPhone"; x[0x0112] = 6; x[0x0132] = "2020:01:02 03:04:05"
x.get_ifd(0x8825)[1] = "N"; x.get_ifd(0x8825)[2] = (31.0, 31.0, 0.0)
im.save(w + "/a.jpg", exif=x, comment=b"SecretComment", quality=90)
im.save(w + "/b.jpg", exif=x, progressive=True)
open(w + "/a.jpg", "ab").write(b"SecretTail" * 20)
im.save(w + "/a.webp", exif=x, xmp=b"<x>Secret</x>")
p = PngImagePlugin.PngInfo(); p.add_text("Author", "Secret"); im.save(w + "/a.png", pnginfo=p, exif=x)
EOF
for f in a.jpg b.jpg a.webp a.png; do run image "$W/$f" "$W/out-$f"; done
python3 - "$W" <<'EOF'
import sys
from PIL import Image
w = sys.argv[1]
for f in ("a.jpg", "b.jpg", "a.webp", "a.png"):
    raw = open(f"{w}/out-{f}", "rb").read()
    a, b = Image.open(f"{w}/{f}"), Image.open(f"{w}/out-{f}")
    assert b"Secret" not in raw and b"2020" not in raw, f
    assert a.tobytes() == b.tobytes(), f
    assert set(b.getexif()) <= {0x0112}, (f, dict(b.getexif()))
    if f.endswith("jpg"): assert b.getexif()[0x0112] == 6
    print("ok  ", f, "pixels the same, notes gone")
EOF
rm -rf "$W"
echo "CORE OK"
