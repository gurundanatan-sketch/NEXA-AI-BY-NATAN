#!/usr/bin/env python3
"""
NEXA AI BY NATAN — isi katalog SOUND EFFECT TikTok dari myinstants.com ke Firebase (Firestore: sound_catalog).
Yang disimpan: nama sound + alamat MP3 per kategori. Aplikasi memutar MP3 langsung dari myinstants.

  python3 tools/isi_sound.py            (15 halaman per kategori)
  python3 tools/isi_sound.py --pages 30 (lebih banyak sound)
"""
import html, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import firebase_tool as ft  # noqa: E402

BASE = "https://www.myinstants.com"
UA = {"User-Agent": "Mozilla/5.0 (Linux; Android 14) NEXA-AI-catalog/1.0"}
# Kategori myinstants (slug) → nama tampilan. Kategori baru di situs ikut terdeteksi otomatis.
NAMES = {
    "__id": "🇮🇩 Populer di Indonesia",
    "__trend": "🔥 Sedang tren",
    "memes": "😂 Meme",
    "sound effects": "🔔 Sound effect",
    "reactions": "😮 Reaksi",
    "tiktok trends": "🎵 Tren TikTok",
    "viral": "🚀 Viral",
    "games": "🎮 Game",
    "anime & manga": "🍥 Anime & manga",
    "movies": "🎬 Film",
    "television": "📺 Televisi",
    "music": "🎶 Musik",
    "pranks": "🤡 Prank",
    "sports": "⚽ Olahraga",
    "whatsapp audios": "💬 Audio WhatsApp",
    "politics": "🏛️ Politik",
}
MP3 = re.compile(r"play\('([^']+?\.mp3)'")
LINK = re.compile(r'class="instant-link[^"]*"[^>]*>([^<]+)</a>')
TITLE = re.compile(r'title="Play (.+?) sound"')
CAT = re.compile(r'href="/en/categories/([^/"]+)/"')


def fetch(url):
    for i in range(3):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30) as r:
                return r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return ""
            time.sleep(2 + i * 3)
        except Exception:
            time.sleep(2 + i * 3)
    return ""


def parse(page):
    out = []
    for block in page.split('class="instant"')[1:]:
        m = MP3.search(block)
        n = LINK.search(block) or TITLE.search(block)
        if m and n:
            u = m.group(1)
            out.append({"n": html.unescape(n.group(1)).strip()[:80], "u": u if u.startswith("http") else BASE + u})
    return out


def category_urls(pages):
    home = fetch(BASE + "/en/index/id/")
    slugs = list(dict.fromkeys(urllib.parse.unquote(s) for s in CAT.findall(home)))
    for s in NAMES:
        if not s.startswith("__") and s not in slugs:
            slugs.append(s)
    cats = [("__id", [BASE + f"/en/index/id/?page={p}" for p in range(1, pages + 1)]),
            ("__trend", [BASE + f"/en/trending/?page={p}" for p in range(1, max(2, pages // 3) + 1)])]
    for s in slugs:
        q = urllib.parse.quote(s)
        cats.append((s, [BASE + f"/en/categories/{q}/?page={p}" for p in range(1, pages + 1)]))
    return cats


def doc_id(slug):
    return re.sub(r"[^a-z0-9]+", "_", slug.lower()).strip("_") or "lainnya"


def main():
    pages = 15
    if "--pages" in sys.argv:
        pages = max(1, int(sys.argv[sys.argv.index("--pages") + 1]))
    ft.token()  # pastikan admin sudah login (setup_firebase.sh)
    total = 0
    cats = category_urls(pages)
    print(f"Mengambil {len(cats)} kategori × hingga {pages} halaman dari myinstants…")
    for order, (slug, urls) in enumerate(cats):
        items, seen = [], set()
        for u in urls:
            got = parse(fetch(u))
            new = [x for x in got if x["u"] not in seen]
            if not new:
                break
            for x in new:
                seen.add(x["u"])
            items += new
            print(f"\r  {NAMES.get(slug, slug)[:28]:<28} {len(items):>5} sound", end="", flush=True)
            time.sleep(0.6)  # sopan ke server myinstants
        print()
        if not items:
            continue
        data = json.dumps(items, ensure_ascii=False, separators=(",", ":"))
        while len(data.encode()) > 900_000:  # batas 1 MB per dokumen Firestore
            items = items[: int(len(items) * 0.85)]
            data = json.dumps(items, ensure_ascii=False, separators=(",", ":"))
        name = NAMES.get(slug, "🔊 " + slug.title())
        ft.set_doc("sound_catalog/" + doc_id(slug), {"name": name, "order": order, "count": len(items),
                                                      "items": data, "updated": int(time.time())})
        total += len(items)
    print(f"✓ Selesai: {total} sound tersimpan di Firebase (koleksi sound_catalog).")
    print("  Di aplikasi: TikTok → 🔊 Sound effect → Pilih → ↻ Muat ulang katalog.")


if __name__ == "__main__":
    main()
