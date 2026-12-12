#!/usr/bin/env bash
# =====================================================================
#  NONA AI BY NATAN — LATIH KATA PANGGILAN (Termux):  nona-latih
#
#  1. Rekaman suaramu (Pengaturan → Panggilan suara → Rekam, lalu "Simpan untuk pelatihan")
#     ada di folder Download/NonaPanggilan/<kata_panggilan>/ → dikirim ke GitHub.
#  2. GitHub melatih model (±30–90 menit), menyimpannya ke aplikasi, lalu build APK baru.
#  3. APK baru diunduh dan layar pasang dibuka.
#
#  Contoh:
#    nona-latih                         → latih "halo nona" + nama-nama bawaan
#    nona-latih "halo nona"             → hanya "halo nona" (lebih cepat)
#    nona-latih "halo nona, halo budi"  → beberapa kata panggilan
# =====================================================================
set -e
REPO="gurundanatan-sketch/NEXA-AI-BY-NATAN"
DEST="$HOME/NEXA-AI-BY-NATAN"
REC="$HOME/storage/downloads/NonaPanggilan"
OUT="$HOME/storage/downloads/nexa_apk"
NAMES="${1:-halo nona, halo nexa, halo bima, halo sari, halo luna, halo jarvis}"
say() { printf '\n\033[1;36m== %s\033[0m\n' "$*"; }
ok()  { printf '   \033[1;32m✓\033[0m %s\n' "$*"; }

[ -d "$DEST/.git" ] || gh repo clone "$REPO" "$DEST"
cd "$DEST"
git pull -q --rebase origin main || true

say "1/4 Rekaman suaramu"
if [ -d "$REC" ] && ls "$REC"/*/*.wav >/dev/null 2>&1; then
  mkdir -p wakeword/recordings
  cp -a "$REC/." wakeword/recordings/
  N="$(ls wakeword/recordings/*/*.wav | wc -l)"
  git add wakeword/recordings
  if git -c user.name=Natan -c user.email=nexa@local commit -qm "Rekaman kata panggilan ($N file)"; then
    git push -q origin main; ok "$N rekaman dikirim"
  else ok "rekaman sudah ada di GitHub ($N file)"; fi
else
  echo "   (tidak ada rekaman di Download/NonaPanggilan — dilatih dengan suara buatan saja)"
fi

say "2/4 Melatih: $NAMES"
START="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
gh workflow run train-wakeword.yml -R "$REPO" -f names="$NAMES"
ID=""
for i in $(seq 1 30); do
  sleep 4
  ID="$(gh run list -R "$REPO" -w train-wakeword.yml -L 3 --json databaseId,createdAt -q ".[] | select(.createdAt >= \"$START\") | .databaseId" | head -1)"
  [ -n "$ID" ] && break
done
[ -n "$ID" ] || { echo "   ✗ Pelatihan tidak ditemukan. Cek tab Actions di GitHub."; exit 1; }
echo "   Pelatihan berjalan (±30–90 menit). Termux boleh dibiarkan; layar HP boleh mati."
if ! gh run watch "$ID" -R "$REPO" --exit-status --interval 60 >/dev/null; then
  echo "   ✗ Pelatihan GAGAL. Kirim screenshot hasil perintah ini ke Claude:"
  echo "     gh run view $ID -R $REPO --log-failed | tail -60"
  exit 1
fi
gh run view "$ID" -R "$REPO" --log 2>/dev/null | grep -o "✓ .*salah bangun.*" | sed 's/^/   /' || true
ok "model selesai dilatih"

say "3/4 Menunggu build APK baru"
BID=""
for i in $(seq 1 40); do
  sleep 6
  BID="$(gh run list -R "$REPO" -w build-apk.yml -L 3 --json databaseId,createdAt -q ".[] | select(.createdAt >= \"$START\") | .databaseId" | head -1)"
  [ -n "$BID" ] && break
done
[ -n "$BID" ] || { echo "   ✗ Build tidak ditemukan. Jalankan: nexa-update"; exit 1; }
gh run watch "$BID" -R "$REPO" --exit-status --interval 15 >/dev/null || { echo "   ✗ Build gagal: gh run view $BID -R $REPO --log-failed | tail -40"; exit 1; }
git pull -q --rebase origin main || true

say "4/4 Mengunduh & memasang"
rm -rf "$OUT"
until gh run download "$BID" -R "$REPO" -D "$OUT" >/dev/null 2>&1; do echo "   koneksi putus, mencoba lagi…"; sleep 3; done
APK="$(find "$OUT" -name '*.apk' | head -1)"
termux-open "$APK" 2>/dev/null || echo "   Buka manual: Download → nexa_apk → $(basename "$APK")"
echo
echo "✅ Selesai. Setelah dipasang: Pengaturan → Panggilan suara → pilih \"Halo Nona\"."
