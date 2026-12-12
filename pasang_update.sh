#!/usr/bin/env bash
# =====================================================================
#  NONA AI BY NATAN — UPDATE SATU PERINTAH (Termux)
#  Kirim kode ke GitHub → tunggu build APK → unduh → buka layar pasang.
#
#  Pertama kali:  unzip -o ~/storage/downloads/NEXA-AI-BY-NATAN-v8.0.1.zip -d ~/.nexa_tmp && bash ~/.nexa_tmp/*/pasang_update.sh
#  Selanjutnya cukup ketik:  nexa-update
#  (otomatis memakai file zip NEXA terbaru di folder Download)
# =====================================================================
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
DEST="$HOME/NEXA-AI-BY-NATAN"
REPO="gurundanatan-sketch/NEXA-AI-BY-NATAN"
OUT="$HOME/storage/downloads/nexa_apk"
say() { printf '\n\033[1;36m== %s\033[0m\n' "$*"; }
ok()  { printf '   \033[1;32m✓\033[0m %s\n' "$*"; }

# Pasang perintah pintas "nexa-update" (sekali saja, diperbarui tiap update)
if [ -f "$SRC/tools/nexa_update.sh" ] && [ -n "$PREFIX" ]; then
  cp "$SRC/tools/nexa_update.sh" "$PREFIX/bin/nexa-update" && chmod +x "$PREFIX/bin/nexa-update"
  cp "$SRC/tools/nexa_update.sh" "$PREFIX/bin/nona-update" && chmod +x "$PREFIX/bin/nona-update"
fi
# Perintah pelatihan kata panggilan "Halo Nona": nona-latih
if [ -f "$SRC/tools/latih_panggilan.sh" ] && [ -n "$PREFIX" ]; then
  cp "$SRC/tools/latih_panggilan.sh" "$PREFIX/bin/nona-latih" && chmod +x "$PREFIX/bin/nona-latih"
fi

[ "$SRC" = "$DEST" ] && { echo "✗ Jalankan dari folder hasil ekstrak zip, bukan dari folder repo."; exit 1; }

say "1/4 Mengirim kode baru ke GitHub"
if [ ! -d "$DEST/.git" ]; then gh repo clone "$REPO" "$DEST"; fi
cd "$DEST"
git pull -q --rebase origin main || true
# Simpan hasil pelatihan kata panggilan & rekaman suara (dibuat di GitHub/HP, tidak ada di zip)
KEEP="$HOME/.nona_keep"; rm -rf "$KEEP"; mkdir -p "$KEEP"
for d in app/src/main/assets/wakeword wakeword/recordings; do
  [ -d "$d" ] && mkdir -p "$KEEP/$(dirname "$d")" && cp -a "$d" "$KEEP/$d"
done
# hapus kode lama (kecuali .git) supaya file yang sudah tidak dipakai ikut terhapus
find . -mindepth 1 -maxdepth 1 ! -name .git -exec rm -rf {} +
cp -a "$SRC/." "$DEST/"
for d in app/src/main/assets/wakeword wakeword/recordings; do
  if [ -d "$KEEP/$d" ]; then mkdir -p "$d"; cp -an "$KEEP/$d/." "$d/"; fi
done
chmod +x gradlew tools/*.sh pasang_update.sh 2>/dev/null || true
# Rekaman "Simpan untuk pelatihan" dari aplikasi (Download/NonaPanggilan) ikut dikirim otomatis
RECDIR="$HOME/storage/downloads/NonaPanggilan"
if ls "$RECDIR"/*/*.wav >/dev/null 2>&1; then mkdir -p wakeword/recordings && cp -a "$RECDIR/." wakeword/recordings/; fi
git add -A
NEWREC="$(git diff --cached --name-only -- wakeword/recordings | sed -n 's#wakeword/recordings/\([^/]*\)/.*#\1#p' | sort -u | tr '_' ' ' | paste -sd, -)"
if git -c user.name=Natan -c user.email=nexa@local commit -qm "NONA update $(date +%Y-%m-%d\ %H:%M)"; then
  git push -q origin main
  ok "terkirim"
  NEW=1
else
  ok "kode sudah sama — memakai build terakhir"
fi
SHA="$(git rev-parse HEAD)"

say "2/4 Menunggu build APK di GitHub (±5 menit)"
ID=""
for i in $(seq 1 30); do
  ID="$(gh run list -R "$REPO" -L 5 --json databaseId,headSha -q ".[] | select(.headSha==\"$SHA\") | .databaseId" 2>/dev/null | head -1)"
  [ -n "$ID" ] && break
  [ -z "$NEW" ] && { gh workflow run build-apk.yml -R "$REPO" >/dev/null 2>&1; NEW=1; }
  sleep 4
done
[ -n "$ID" ] || { echo "   ✗ Build tidak ditemukan. Cek tab Actions di GitHub."; exit 1; }
if ! gh run watch "$ID" -R "$REPO" --exit-status --interval 15 >/dev/null; then
  echo "   ✗ Build GAGAL. Kirim screenshot hasil perintah ini ke Claude:"
  echo "     gh run view $ID -R $REPO --log-failed | tail -40"
  exit 1
fi
ok "build berhasil"

say "3/4 Mengunduh APK"
rm -rf "$OUT"
until gh run download "$ID" -R "$REPO" -D "$OUT" >/dev/null 2>&1; do echo "   koneksi putus, mencoba lagi…"; sleep 3; done
APK="$(find "$OUT" -name '*.apk' | head -1)"
[ -n "$APK" ] || { echo "   ✗ File APK tidak ditemukan."; exit 1; }
ok "$(basename "$APK")  →  Download/nexa_apk"

say "4/4 Membuka layar pemasangan"
echo "   Tekan PERBARUI / INSTALL. (Bila diminta izin 'instal aplikasi tak dikenal' untuk Termux, aktifkan lalu kembali.)"
termux-open "$APK" 2>/dev/null || echo "   Buka manual: File Manager → Download → nexa_apk → ketuk file APK."
echo
# ------------------------------------------------------------------ pelatihan "Halo Nona" otomatis
# Dilatih HANYA bila model belum ada di aplikasi, atau ada rekaman suara baru — supaya tidak boros kuota GitHub.
TRAIN=""
if [ ! -f app/src/main/assets/wakeword/index.json ]; then
  TRAIN="halo nona, halo nexa, halo bima, halo sari, halo luna, halo jarvis"
elif [ -n "$NEWREC" ]; then
  TRAIN="$NEWREC"
fi
if [ -n "$TRAIN" ] && [ -f tools/latih_panggilan.sh ]; then
  RUNNING="$(gh run list -R "$REPO" -w train-wakeword.yml -L 1 --json status -q '.[0].status' 2>/dev/null || true)"
  if [ "$RUNNING" = "in_progress" ] || [ "$RUNNING" = "queued" ]; then
    echo "🎙️ Pelatihan kata panggilan sedang berjalan di GitHub — Termux ikut menunggu lalu memasang hasilnya."
    bash tools/latih_panggilan.sh "$TRAIN"
    exit 0
  else
    echo "🎙️ Pasang dulu APK di atas. Termux lanjut otomatis melatih kata panggilan: $TRAIN"
    echo "   (±30–90 menit — biarkan Termux terbuka; APK baru akan terbuka sendiri)"
    bash tools/latih_panggilan.sh "$TRAIN"
    exit 0
  fi
fi
echo "✅ Selesai. Update berikutnya cukup ketik:  nexa-update  (atau nona-update)"
