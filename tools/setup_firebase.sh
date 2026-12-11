#!/usr/bin/env bash
# =====================================================================
#  NEXA AI BY NATAN — SAMBUNGKAN FIREBASE dari Termux (sekali saja)
#  Mengatur: login Email & Google, database Firestore + aturannya,
#  akun admin pembuat, kunci TikTok Euler Stream, lalu build APK baru.
#
#  Pakai:  cd ~/NEXA-AI-BY-NATAN && bash tools/setup_firebase.sh
#  Aman diulang kapan saja (mis. ganti kunci TikTok).
# =====================================================================
set -e
REPO="gurundanatan-sketch/NEXA-AI-BY-NATAN"
PKG="com.natan.nexa"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
W="$HOME/.nexa_firebase"; mkdir -p "$W"; chmod 700 "$W"
FT="python3 $ROOT/tools/firebase_tool.py"
say()  { printf '\n\033[1;36m== %s\033[0m\n' "$*"; }
ok()   { printf '   \033[1;32m✓\033[0m %s\n' "$*"; }
warn() { printf '   \033[1;33m⚠\033[0m %s\n' "$*"; }
fail() { printf '\n   \033[1;31m✗ %s\033[0m\n' "$*"; exit 1; }
jsonget() { python3 -c 'import json,sys
t=open(sys.argv[1]).read(); t=t[t.find("{"):]
r=json.loads(t)
for k in sys.argv[2].split("."):
    r=r[int(k)] if isinstance(r,list) else r.get(k,"")
print(r)' "$@"; }

# ---------------------------------------------------------------------
say "1/9 Menyiapkan alat (pertama kali bisa 3–5 menit)…"
command -v python3  >/dev/null || pkg install -y python
command -v node     >/dev/null || pkg install -y nodejs-lts
command -v gh       >/dev/null || pkg install -y gh
command -v keytool  >/dev/null || pkg install -y openjdk-17
command -v firebase >/dev/null || npm install -g firebase-tools
ok "alat siap"

# ---------------------------------------------------------------------
say "2/9 Login Firebase (pakai akun Google pemilik proyek)"
if ! firebase projects:list --json >"$W/projects.json" 2>/dev/null || ! grep -q '"success"' "$W/projects.json"; then
  echo "   Sebentar lagi muncul tautan. Buka tautannya, pilih akun Google kamu,"
  echo "   izinkan, SALIN kode yang muncul, lalu TEMPEL di sini dan tekan Enter."
  firebase login --no-localhost
  firebase projects:list --json >"$W/projects.json" || fail "Gagal membaca daftar proyek."
fi
mapfile -t PJ < <(python3 -c 'import json,sys
t=open(sys.argv[1]).read(); t=t[t.find("{"):]
for p in json.loads(t).get("result",[]): print(p["projectId"]+"|"+(p.get("displayName") or p["projectId"]))' "$W/projects.json")
[ ${#PJ[@]} -eq 0 ] && fail "Tidak ada proyek Firebase di akun ini. Buat dulu di console.firebase.google.com"
if [ ${#PJ[@]} -eq 1 ]; then
  PROJECT="${PJ[0]%%|*}"
else
  for i in "${!PJ[@]}"; do echo "   $((i+1))) ${PJ[$i]#*|}  (${PJ[$i]%%|*})"; done
  read -r -p "   Ketik NOMOR proyek untuk NEXA lalu Enter: " N
  PROJECT="${PJ[$((N-1))]%%|*}"
fi
[ -n "$PROJECT" ] || fail "Proyek tidak dipilih."
ok "proyek: $PROJECT"

# ---------------------------------------------------------------------
say "3/9 Mendaftarkan aplikasi Android ($PKG) di Firebase"
APP_ID=""
firebase apps:list ANDROID --project "$PROJECT" --json >"$W/apps.json" 2>/dev/null || true
for id in $(python3 -c 'import json,sys
try:
  t=open(sys.argv[1]).read(); t=t[t.find("{"):]
  for a in json.loads(t).get("result",[]): print(a.get("appId",""))
except Exception: pass' "$W/apps.json"); do
  firebase apps:sdkconfig ANDROID "$id" --project "$PROJECT" --json >"$W/sdk.json" 2>/dev/null || continue
  $FT sdkconfig "$W/sdk.json" "$W/google-services.json" 2>/dev/null || continue
  if grep -q "\"$PKG\"" "$W/google-services.json"; then APP_ID="$id"; break; fi
done
if [ -z "$APP_ID" ]; then
  firebase apps:create ANDROID "NEXA AI BY NATAN" --package-name "$PKG" --project "$PROJECT" --json >"$W/create.json" \
    || fail "Gagal membuat aplikasi Android di Firebase."
  APP_ID="$(jsonget "$W/create.json" result.appId)"
fi
ok "aplikasi Android: $APP_ID"

# ---------------------------------------------------------------------
say "4/9 Sidik jari tanda tangan (SHA-1) — wajib untuk login Google"
SHA1=""; SHA256=""
KS="$HOME/nexa-release.jks"
[ -f "$KS" ] || KS="$HOME/storage/downloads/NEXA-release-KEY-BACKUP.jks"
if [ -f "$KS" ]; then
  for t in 1 2 3; do
    read -r -s -p "   Password kunci tanda tangan (yang dibuat saat setup_signing): " KP; echo
    if OUT="$(keytool -list -v -keystore "$KS" -storepass "$KP" 2>/dev/null)"; then
      SHA1="$(printf '%s\n' "$OUT" | grep -m1 'SHA1:' | awk '{print $2}')"
      SHA256="$(printf '%s\n' "$OUT" | grep -m1 'SHA256:' | awk '{print $2}')"
      break
    fi
    warn "password salah, coba lagi"
  done
else
  warn "file kunci tanda tangan tidak ditemukan (~/nexa-release.jks)"
fi
if [ -z "$SHA1" ]; then
  echo "   SHA-1 juga tercetak di log build GitHub terbaru (baris 'NEXA_SHA1=')."
  read -r -p "   Tempel SHA-1 (atau Enter untuk lewati — login Google belum bisa): " SHA1
fi
for h in "$SHA1" "$SHA256"; do
  [ -n "$h" ] || continue
  if firebase apps:android:sha:create "$APP_ID" "${h//:/}" --project "$PROJECT" >"$W/sha.log" 2>&1 \
     || grep -qi "already" "$W/sha.log"; then ok "sidik jari terdaftar: ${h:0:20}…"
  else warn "gagal mendaftarkan sidik jari: $(tail -n1 "$W/sha.log")"; fi
done

# ---------------------------------------------------------------------
say "5/9 Mengambil konfigurasi aplikasi (google-services.json)"
sleep 3
firebase apps:sdkconfig ANDROID "$APP_ID" --project "$PROJECT" --json >"$W/sdk.json" || fail "Gagal mengambil konfigurasi."
$FT sdkconfig "$W/sdk.json" "$W/google-services.json"
eval "$($FT gservices "$W/google-services.json")"     # → API_KEY, PROJECT, WEB_CLIENT
if [ -z "$WEB_CLIENT" ]; then
  warn "Login Google belum aktif di proyek ini."
  echo "   Buka console.firebase.google.com → proyek $PROJECT → Authentication → Sign-in method"
  echo "   → Google → Enable → Save. Di situ juga ada 'Web client ID' (Web SDK configuration)."
  read -r -p "   Tempel Web client ID (…apps.googleusercontent.com) atau Enter untuk lewati: " WEB_CLIENT
fi
cp "$W/google-services.json" "$HOME/storage/downloads/NEXA-google-services.json" 2>/dev/null || true
$FT conf "api_key=$API_KEY" "project=$PROJECT" "sha1=$SHA1" "app_id=$APP_ID"
ok "konfigurasi siap (Web client: ${WEB_CLIENT:+ada}${WEB_CLIENT:-BELUM})"

# ---------------------------------------------------------------------
say "6/9 Akun admin pembuat aplikasi"
echo "   Pakai email kamu sendiri. Akun ini yang boleh mengubah kunci TikTok & sound,"
echo "   dan membaca saran dari pengguna. Login di aplikasi juga pakai email yang sama."
$FT login || fail "Login admin gagal."
OWNER_UID="$($FT uid)"
[ -n "$OWNER_UID" ] || fail "UID admin kosong."

# ---------------------------------------------------------------------
say "7/9 Database Firestore & aturannya"
firebase firestore:databases:list --project "$PROJECT" --json >"$W/dbs.json" 2>/dev/null || true
if ! grep -q '(default)' "$W/dbs.json"; then
  if firebase firestore:databases:create "(default)" --location asia-southeast2 --project "$PROJECT" >"$W/db.log" 2>&1; then
    ok "database dibuat (Jakarta)"; sleep 5
  else
    warn "database belum bisa dibuat otomatis: $(tail -n1 "$W/db.log")"
    echo "   Buat manual: Firebase Console → Firestore Database → Create database"
    echo "   → lokasi asia-southeast2 (Jakarta) → Production mode → Create. Lalu tekan Enter."
    read -r _
  fi
fi
cp "$ROOT/firebase/firebase.json" "$W/firebase.json"
sed "s/__OWNER_UID__/$OWNER_UID/" "$ROOT/firebase/firestore.rules" >"$W/firestore.rules"
( cd "$W" && firebase deploy --only firestore:rules --project "$PROJECT" --non-interactive ) \
  || fail "Gagal memasang aturan database. Pastikan Firestore sudah dibuat, lalu ulangi skrip."
ok "aturan database terpasang"

# ---------------------------------------------------------------------
say "8/9 Data pusat: pembuat aplikasi & kunci TikTok (Euler Stream)"
$FT set config/app "$(python3 -c 'import json,sys,time;print(json.dumps({"owner_uid":sys.argv[1],"owner_email":sys.argv[2],"updated":int(time.time())}))' "$OWNER_UID" "$(python3 -c 'import json,os;print(json.load(open(os.path.expanduser("~/.nexa_firebase/config.json"))).get("owner_email",""))')")" >/dev/null
ok "akun pembuat tercatat"
read -r -s -p "   Tempel kunci Euler Stream (euler_…) lalu Enter [Enter = tidak diubah]: " EK; echo
EK="$(printf '%s' "$EK" | tr -d '[:space:]')"
if [ -n "$EK" ]; then
  $FT set config/tiktok "$(python3 -c 'import json,sys;print(json.dumps({"euler_key":sys.argv[1]}))' "$EK")" >/dev/null
  ok "kunci TikTok tersimpan di Firebase — semua pengguna bisa langsung pakai"
fi

# ---------------------------------------------------------------------
say "9/9 Menanam konfigurasi Firebase ke aplikasi (GitHub Secrets)"
printf '%s' "$API_KEY"    | gh secret set NEXA_FB_API_KEY -R "$REPO"
printf '%s' "$PROJECT"    | gh secret set NEXA_FB_PROJECT_ID -R "$REPO"
printf '%s' "$WEB_CLIENT" | gh secret set NEXA_FB_WEB_CLIENT_ID -R "$REPO"
# Kunci lama yang tidak dipakai lagi (Gemini kini milik tiap pengguna; Fish/OpenAI/ElevenLabs/server dihapus)
for s in NEXA_GEMINI_KEY NEXA_FISH_KEY NEXA_TIKTOK_KEY NEXA_OPENAI_KEY NEXA_ELEVEN_KEY NEXA_SERVER_URL NEXA_APP_TOKEN; do
  gh secret delete "$s" -R "$REPO" >/dev/null 2>&1 || true
done
ok "tersimpan"

echo
read -r -p "Isi katalog sound effect myinstants sekarang? (y/n): " YN
if [ "$YN" = "y" ] || [ "$YN" = "Y" ]; then bash "$ROOT/tools/isi_sound.sh"; fi

gh workflow run build-apk.yml -R "$REPO" >/dev/null && ok "Build APK baru dimulai (±5 menit) — lihat tab Actions"
echo
echo "✅ SELESAI. Firebase tersambung."
echo "   Simpan baik-baik: ~/.nexa_firebase (berisi akses admin) — JANGAN dibagikan."
