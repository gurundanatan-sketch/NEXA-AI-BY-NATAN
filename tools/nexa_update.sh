#!/usr/bin/env bash
# Perintah pintas Termux:  nexa-update / nona-update
# Memakai file NEXA-AI-BY-NATAN-*.zip TERBARU di folder Download, lalu menjalankan pasang_update.sh di dalamnya.
set -e
DL="$HOME/storage/downloads"
ZIP="$(ls -t "$DL"/NEXA-AI-BY-NATAN-*.zip "$DL"/NONA-AI-BY-NATAN-*.zip 2>/dev/null | head -1)"
if [ -z "$ZIP" ]; then
  echo "✗ Tidak ada file NONA-AI-BY-NATAN-….zip / NEXA-AI-BY-NATAN-….zip di folder Download."
  echo "  Unduh dulu file zip dari Claude, lalu ketik lagi: nexa-update"
  exit 1
fi
echo "== Memakai: $(basename "$ZIP")"
TMP="$HOME/.nexa_update_tmp"
rm -rf "$TMP" && mkdir -p "$TMP"
unzip -q -o "$ZIP" -d "$TMP"
DIR="$(find "$TMP" -mindepth 1 -maxdepth 1 -type d | head -1)"
exec bash "$DIR/pasang_update.sh"
