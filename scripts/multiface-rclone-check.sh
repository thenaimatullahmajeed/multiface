#!/usr/bin/env bash
# Runs MultiFace's real rclone arguments against the current rclone release:
# the local S3 server must store what is PUT (no leftover temporary files),
# and the two-way mirror must carry new, changed and deleted files both ways.
set -euo pipefail
W=$(mktemp -d)
cd "$W"
ver=$(curl -fsSL https://downloads.rclone.org/version.txt | awk '{print $2}')
curl -fsSLO "https://downloads.rclone.org/$ver/rclone-$ver-linux-amd64.zip"
unzip -q "rclone-$ver-linux-amd64.zip"
R="$W/rclone-$ver-linux-amd64/rclone"
"$R" version > version.txt && head -1 version.txt
ARGS() { (cd "$GITHUB_WORKSPACE/multiface-core" && cargo run -q --example rclone_args -- "$@"); }

mkdir -p store/profiles remote cache work
mapfile -t SERVE < <(ARGS serve 18999 "$W/store" "$W/cache")
"$R" "${SERVE[@]}" &
SP=$!
trap 'kill $SP 2>/dev/null || true' EXIT
for i in $(seq 50); do nc -z 127.0.0.1 18999 && break; sleep 0.2; done
export RCLONE_CONFIG_S3_TYPE=s3 RCLONE_CONFIG_S3_PROVIDER=Rclone \
  RCLONE_CONFIG_S3_ENDPOINT=http://127.0.0.1:18999 \
  RCLONE_CONFIG_S3_ACCESS_KEY_ID=testkey RCLONE_CONFIG_S3_SECRET_ACCESS_KEY=testsecret
echo '{"v":1}' > m1.json
echo '{"v":2,"pad":"'"$(head -c 3000 /dev/zero | tr '\0' x)"'"}' > m2.json
"$R" copyto m1.json s3:profiles/profiles/p1/manifest.json
"$R" copyto m2.json s3:profiles/profiles/p1/manifest.json
"$R" cat s3:profiles/profiles/p1/manifest.json | cmp - m2.json
sleep 2
cmp store/profiles/profiles/p1/manifest.json m2.json
if find store -name '.rclone_temp_put_*' | grep -q .; then echo "temp files left"; exit 1; fi
echo "serve OK"

BI() { mapfile -t A < <(ARGS bisync "$W/store" "$W/work" "$1"); A=("${A[@]/#mf:/$W/remote}"); "$R" "${A[@]}"; }
BI 1
cmp remote/profiles/profiles/p1/manifest.json m2.json
echo hi > remote/profiles/from-remote.txt
"$R" copyto m1.json s3:profiles/profiles/p1/manifest.json
touch store/profiles/.rclone_temp_put_junk
sleep 2
BI 0
cmp store/profiles/from-remote.txt <(echo hi)
cmp remote/profiles/profiles/p1/manifest.json m1.json
test ! -e remote/profiles/.rclone_temp_put_junk
rm remote/profiles/from-remote.txt
echo '{"v":3}' > remote/profiles/profiles/p1/manifest.json
touch -d '+1 minute' remote/profiles/profiles/p1/manifest.json
BI 0
test ! -e store/profiles/from-remote.txt
sleep 6
"$R" cat s3:profiles/profiles/p1/manifest.json | cmp - remote/profiles/profiles/p1/manifest.json
echo "bisync OK"

# A new PC (or a fresh Windows): an empty folder, the same Drive. Everything
# comes back and nothing is lost on the Drive.
cp -r remote before
mkdir -p store2/profiles work2
mapfile -t A < <(ARGS bisync "$W/store2" "$W/work2" 1)
"$R" "${A[@]/#mf:/$W/remote}"
diff -r before/profiles store2/profiles
diff -r before remote
echo "restore OK"
