#!/usr/bin/env bash
# NEXA AI BY NATAN — isi / perbarui katalog sound effect TikTok (myinstants → Firebase).
# Pakai:  bash tools/isi_sound.sh            (±15 halaman per kategori, ±5–10 menit)
#         bash tools/isi_sound.sh --pages 30 (lebih banyak)
# Syarat: sudah pernah menjalankan tools/setup_firebase.sh
set -e
command -v python3 >/dev/null || pkg install -y python
python3 "$(dirname "$0")/isi_sound.py" "$@"
