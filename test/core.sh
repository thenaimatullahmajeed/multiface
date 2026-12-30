#!/usr/bin/env bash
# Checks link reading, captions and the metadata cleaner on real files.
# Needs java, ffmpeg, ffprobe and python3 with Pillow.
set -euo pipefail
cd "$(dirname "$0")/.."
W=$(mktemp -d)
P=src/com/naimat/multiface/save
javac -d "$W/c" $P/Links.java $P/Captions.java $P/Plan.java $P/Mp4Cleaner.java $P/ImageCleaner.java $P/Joiner.java test/CoreTest.java
run() { java -cp "$W/c" CoreTest "$@"; }
run text
# A name that is given twice on the page would silently take the place of the first one.
D=$(grep -oE "^(async )?function [A-Za-z_0-9]+" assets/index.html | sort | uniq -d); [ -z "$D" ] || { echo "FAIL twice on the page: $D"; exit 1; }
javac -d "$W/c" -cp "$W/c" $P/Day.java test/DayTest.java && java -cp "$W/c" DayTest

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
  if [ $f != fragment.mp4 ] && grep -qaE "x264|libx" "$W/$f"; then echo "FAIL $f still names its encoder"; exit 1; fi
  if grep -qa Secret "$W/$f"; then echo "FAIL $f still tells its source"; exit 1; fi
  ffprobe -v error -show_format -show_streams "$W/$f" | grep "TAG:" | sort -u
  if ffprobe -v error -show_format -show_streams "$W/$f" | grep -qE "TAG:(location|title|comment|make|model)|2020-01"; then exit 1; fi
done

# Picture and sound kept apart, as the sharpest copies are: every frame, every
# piece of sound and their timing must be the same after joining, from 0 on.
frames() { ffmpeg -v error -i "$1" -map "0:$2" -c copy -f framemd5 - | grep -v '^#' | awk -F, '{print $6}'; }
drawn() { ffmpeg -v error -i "$1" -map 0:v -fps_mode passthrough -f framemd5 - | grep -v '^#' | awk -F, '{print $NF}'; }
for how in "libx264 +frag_keyframe+empty_moov+default_base_moof" "libx265 +dash+frag_keyframe" "libx264 +dash+frag_keyframe+negative_cts_offsets" "libvpx-vp9 +dash+frag_keyframe" "libsvtav1 +dash+frag_keyframe"; do
  set -- $how
  ffmpeg -v error -y -f lavfi -i testsrc2=s=360x640:d=7:r=30 -f lavfi -i "sine=d=7:b=2" -c:v "$1" -g 48 -pix_fmt yuv420p -c:a aac "$W/both.mp4" 2>/dev/null
  ffmpeg -v error -y -i "$W/both.mp4" -an -c copy -movflags "$2" "$W/v.mp4"
  ffmpeg -v error -y -i "$W/both.mp4" -vn -c copy -movflags "$2" "$W/s.mp4"
  rm -f "$W/j.mp4"; run join "$W/v.mp4" "$W/s.mp4" "$W/j.mp4"
  cmp <(frames "$W/both.mp4" v) <(frames "$W/j.mp4" v); cmp <(frames "$W/both.mp4" a) <(frames "$W/j.mp4" a)
  cmp <(drawn "$W/both.mp4") <(drawn "$W/j.mp4")
  python3 - "$W/v.mp4" "$W/s.mp4" "$W/j.mp4" <<'EOF'
import json, subprocess, sys
def at(f, k):
    o = subprocess.run(["ffprobe", "-v", "error", "-select_streams", k, "-show_entries", "packet=pts_time", "-of", "json", f], capture_output=True, text=True).stdout
    return sorted(float(p["pts_time"]) for p in json.loads(o)["packets"])
for k, part in ("v", sys.argv[1]), ("a", sys.argv[2]):
    a, b = at(part, k), at(sys.argv[3], k)
    assert abs(b[0]) < 0.03 and len(a) == len(b) and max(abs(x - a[0] - y + b[0]) for x, y in zip(a, b)) < 0.002, (k, a[:3], b[:3], a[-1], b[-1])
EOF
  run mp4 "$W/j.mp4" "$NOW"
  if grep -qaE "x26[45]|libx" "$W/j.mp4"; then echo "FAIL the encoder still stands in $how"; exit 1; fi
  cmp <(drawn "$W/both.mp4") <(drawn "$W/j.mp4")
  echo "ok   joined $how: every frame, sound and timing the same"
done

# Notes that share a unit with something a player needs: only the words go.
ffmpeg -v error -y -f lavfi -i testsrc2=s=320x240:d=2 -c:v libx264 -x264-params nal-hrd=vbr:vbv-maxrate=900:vbv-bufsize=900 -pix_fmt yuv420p -bsf:v h264_metadata=sei_user_data=086f3693-b7b3-4f2c-9653-21492feee5b8+SecretNote "$W/n.mp4"
before=$(drawn "$W/n.mp4"); grep -qa SecretNote "$W/n.mp4"; run mp4 "$W/n.mp4" "$NOW"
if grep -qaE "SecretNote|x264" "$W/n.mp4"; then echo "FAIL a note stays"; exit 1; fi
[ "$before" = "$(drawn "$W/n.mp4")" ] && [ -z "$(ffmpeg -v warning -i "$W/n.mp4" -f null - 2>&1)" ] && echo "ok   words between the pictures are gone, every picture the same"

python3 - "$W" <<'EOF'
import sys
from PIL import Image, ImageCms, PngImagePlugin
w = sys.argv[1]
im = Image.effect_noise((320, 200), 60).convert("RGB")
x = Image.Exif(); x[0x010F] = "SecretPhone"; x[0x0112] = 6; x[0x0132] = "2020:01:02 03:04:05"
x.get_ifd(0x8825)[1] = "N"; x.get_ifd(0x8825)[2] = (31.0, 31.0, 0.0)
icc = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
icc = icc[:4] + b"Scrt" + icc[8:48] + b"Scrt" + icc[52:]
im.save(w + "/a.jpg", exif=x, icc_profile=icc, comment=b"SecretComment", quality=90)
im.save(w + "/b.jpg", exif=x, progressive=True)
open(w + "/a.jpg", "ab").write(b"SecretTail" * 20)
im.save(w + "/a.webp", exif=x, icc_profile=icc, xmp=b"<x>Secret</x>")
p = PngImagePlugin.PngInfo(); p.add_text("Author", "Secret"); im.save(w + "/a.png", pnginfo=p, exif=x, icc_profile=icc)
EOF
for f in a.jpg b.jpg a.webp a.png; do run image "$W/$f" "$W/out-$f"; done
python3 - "$W" <<'EOF'
import sys, io
from PIL import Image, ImageCms
w = sys.argv[1]
for f in ("a.jpg", "b.jpg", "a.webp", "a.png"):
    raw = open(f"{w}/out-{f}", "rb").read()
    a, b = Image.open(f"{w}/{f}"), Image.open(f"{w}/out-{f}")
    assert b"Secret" not in raw and b"2020" not in raw, f
    assert a.tobytes() == b.tobytes(), f
    assert set(b.getexif()) <= {0x0112}, (f, dict(b.getexif()))
    if f != "b.jpg":
        p, q = a.info["icc_profile"], b.info["icc_profile"]
        assert b"Scrt" in p and b"Scrt" not in q and len(p) == len(q), f
        srgb = ImageCms.createProfile("sRGB")
        same = [ImageCms.profileToProfile(im.convert("RGB"), io.BytesIO(k), ImageCms.createProfile("LAB"), outputMode="LAB").tobytes() for im, k in ((a, p), (b, q))]
        assert same[0] == same[1], f
        assert all(t not in q.decode("latin1").replace("\0", "") for t in ("lcms", "FB")), f
        print("ok  ", f, "the same colours, nobody's name in the profile")
    if f.endswith("jpg"): assert b.getexif()[0x0112] == 6
    print("ok  ", f, "pixels the same, notes gone")
EOF
rm -rf "$W"
node test/twin.js
echo "CORE OK"
