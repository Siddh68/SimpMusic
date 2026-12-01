#!/usr/bin/env bash
# Sign live/config.json so installed apps accept it (LiveConfigManager / LiveConfigSignature).
#
#   scripts/live/publish.sh            # sign, verify, then commit and push live/ yourself
#
# The private key stays on this PC: $SIMPMUSIC_LIVE_KEY, default ~/.simpmusic-live/ed25519-private.pem
# (created once with: openssl genpkey -algorithm ed25519 -out ~/.simpmusic-live/ed25519-private.pem).
# Keep a backup of it somewhere safe: without it no new live file can ever be published, and the
# public key built into the app would have to change with a new app build.
#
# Bump "version" in config.json every time: apps ignore a file that is not newer than theirs.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
KEY="${SIMPMUSIC_LIVE_KEY:-$HOME/.simpmusic-live/ed25519-private.pem}"
CFG="$ROOT/live/config.json"
SIG="$ROOT/live/config.json.sig"
[ -f "$KEY" ] || { echo "error: private key not found at $KEY" >&2; exit 1; }
# The app checks the exact bytes it downloads: no CR, no BOM.
sed -i 's/\r$//' "$CFG"
python -c "import json,sys; json.load(open(sys.argv[1], encoding='utf-8'))" "$CFG" || { echo "error: config.json is not valid JSON" >&2; exit 1; }
TMP="$(mktemp)"
openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$CFG" -out "$TMP"
base64 -w0 "$TMP" > "$SIG"
# Check it with the public half before anything goes out.
openssl pkey -in "$KEY" -pubout -out "$TMP.pub"
openssl pkeyutl -verify -pubin -inkey "$TMP.pub" -rawin -in "$CFG" -sigfile "$TMP" >/dev/null
rm -f "$TMP" "$TMP.pub"
echo "signed: $(python -c "import json,sys; print('version', json.load(open(sys.argv[1], encoding='utf-8'))['version'])" "$CFG")"
echo "now commit and push live/config.json and live/config.json.sig on the ios branch"
