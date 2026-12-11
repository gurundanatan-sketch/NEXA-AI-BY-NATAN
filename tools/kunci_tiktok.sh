#!/usr/bin/env bash
# NEXA AI BY NATAN — ganti kunci TikTok (Euler Stream) yang dipakai SEMUA pengguna. Tanpa build ulang.
# Pakai:  bash tools/kunci_tiktok.sh
set -e
command -v python3 >/dev/null || pkg install -y python
FT="python3 $(dirname "$0")/firebase_tool.py"
read -r -s -p "Tempel kunci Euler Stream baru (euler_…) lalu Enter: " EK; echo
EK="$(printf '%s' "$EK" | tr -d '[:space:]')"
[ -n "$EK" ] || { echo "Kosong — dibatalkan."; exit 1; }
$FT set config/tiktok "$(python3 -c 'import json,sys;print(json.dumps({"euler_key":sys.argv[1]}))' "$EK")"
echo "✓ Kunci TikTok diperbarui. Pengguna cukup Putus & Sambung lagi."
