#!/usr/bin/env python3
"""
Pelatihan kata panggilan (wake word) untuk NONA AI BY NATAN — dijalankan otomatis di GitHub Actions.

Alur:
  1. Contoh suara POSITIF ("halo nona") dibuat dengan suara buatan Piper (ratusan pembicara, cepat/lambat,
     logat berbeda) + rekaman pengguna sendiri (wakeword/recordings/<slug>/*.wav, opsional).
  2. Contoh NEGATIF: kata-kata mirip ("halo", "nona", "halo nana", "nonton" …), kalimat bahasa Indonesia,
     potongan awal kata panggilan, bising, + fitur audio umum openWakeWord (±11 jam ucapan/bising).
  3. Semua diubah menjadi fitur "speech embedding" openWakeWord (16 × 96) — sama persis dengan yang
     dihitung aplikasi di HP (melspectrogram.tflite + embedding_model.tflite).
  4. Jaringan kecil (MLP) dilatih membedakan positif vs negatif, ambang dipilih supaya salah bangun
     ≤ ±0,5 kali per jam, lalu disimpan sebagai JSON (bobot float32 base64) untuk aplikasi.

Pemakaian:  python wakeword/train.py --phrase "halo nona" --out out/
"""
import argparse, base64, glob, json, math, os, random, re, sys, time, urllib.request, wave

import numpy as np
from scipy import signal

SR = 16000
CLIP = 32000                       # 2,0 detik → tepat 16 embedding
FEAT_URL = "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/"
FEAT_FILES = ["melspectrogram.onnx", "embedding_model.onnx", "melspectrogram.tflite", "embedding_model.tflite"]
NEG_FEAT_URL = "https://huggingface.co/datasets/davidscripka/openwakeword_features/resolve/main/validation_set_features.npy"
HF = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
VOICES = [  # (path, bobot) — bobot = seberapa sering dipakai
    ("en/en_US/libritts_r/medium/en_US-libritts_r-medium", 0.55),   # 904 pembicara
    ("en/en_US/l2arctic/medium/en_US-l2arctic-medium", 0.20),       # 24 pembicara non-Amerika (logat beragam)
    ("id/id_ID/news_tts/medium/id_ID-news_tts-medium", 0.25),       # suara bahasa Indonesia
]
NAMES_MIRIP = ["nana", "nina", "mama", "kakak", "semua", "sayang", "bos", "bro", "dunia", "nonik", "mona", "dona",
               "rona", "lona", "noni", "nora", "nada", "bunda", "teman", "guys", "kawan", "anak", "sobat", "om", "tante"]
SAPA_LAIN = ["hai", "ya", "eh", "kalo", "alo", "yuk", "oh", "aduh", "wah", "nah", "dear", "hey", "selamat pagi", "permisi"]
KATA_LAIN = ["nonton", "nanti", "nomor", "nolong", "nonstop", "noda", "hallo", "halo", "hello", "holla", "ala", "aloha",
             "kalau", "alon", "salon", "galon", "balon", "melon", "nonaktif", "nobar", "naik", "nasi", "nama", "nah"]
KALIMAT = [
    "selamat datang di live aku teman teman", "terima kasih sudah follow ya", "makasih kakak untuk hadiahnya",
    "aku lagi ngobrol sama tamu di live", "jangan lupa tap tap layarnya ya", "siapa yang mau naik ke live",
    "hari ini kita bahas tentang teknologi", "coba kamu buka kameranya dulu", "suaranya kedengeran nggak",
    "aku tunanetra tapi tetap semangat", "nanti malam kita live lagi ya", "kamu dari kota mana kak",
    "boleh minta tolong share live ini", "yang baru datang salam kenal ya", "aku mau makan dulu sebentar",
    "tolong kecilkan suaranya sedikit", "ini lagu kesukaan aku", "besok ada acara di gereja", "ayo kita doa bersama",
    "baca alkitab yohanes pasal tiga", "kirim pesan ke ibu sekarang", "buka youtube cari lagu santai",
    "cuaca hari ini cerah sekali", "jam berapa sekarang", "aku capek banget hari ini", "selamat malam semuanya",
    "halo semuanya apa kabar", "halo kakak kakak semua", "nona manis siapa yang punya", "noni noni datang lagi",
    "nanti aku telepon kamu ya", "nonton film yuk nanti malam", "aku punya teman namanya nana",
    "kamu suka makan nasi goreng", "jangan lupa minum air putih", "semoga sehat selalu ya", "wah keren banget",
    "aduh sinyalnya jelek", "oke siap laksanakan", "nggak apa apa santai aja", "ya ampun lucu banget",
    "hello everyone welcome to my live", "thank you for the gift", "how are you today", "see you tomorrow",
]


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def fetch(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return path
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    for i in range(4):
        try:
            log("unduh", url)
            urllib.request.urlretrieve(url, path + ".part")
            os.replace(path + ".part", path)
            return path
        except Exception as e:
            log("  gagal:", e)
            time.sleep(3 * (i + 1))
    raise RuntimeError("tidak bisa mengunduh " + url)


def slugify(p):
    return re.sub(r"[^a-z0-9]+", "_", p.lower()).strip("_")


# ------------------------------------------------------------------ suara buatan (Piper)
class Tts:
    def __init__(self, cache):
        from piper import PiperVoice
        self.voices = []
        for path, w in VOICES:
            try:
                m = fetch(HF + path + ".onnx", os.path.join(cache, os.path.basename(path) + ".onnx"))
                c = fetch(HF + path + ".onnx.json", m + ".json")
                v = PiperVoice.load(m, config_path=c)
                n = max(1, int(getattr(v.config, "num_speakers", 1) or 1))
                self.voices.append((v, n, w, path.split("/")[1]))
                log("suara", os.path.basename(path), "pembicara:", n)
            except Exception as e:
                log("  lewati suara", path, e)
        if not self.voices:
            raise RuntimeError("tidak ada suara Piper")
        try:
            from piper_phonemize import phonemize_espeak
            self.phon = phonemize_espeak
        except Exception:
            self.phon = None

    def say(self, text, rng):
        v, n, _, lang = rng.choices(self.voices, weights=[x[2] for x in self.voices])[0]
        spk = rng.randrange(n) if n > 1 else None
        ls = rng.uniform(0.75, 1.35)            # cepat / lambat
        ns = rng.uniform(0.4, 0.9)
        nw = rng.uniform(0.5, 1.0)
        raw = b""
        try:
            # Ucapan bergaya Indonesia: fonem dari espeak "id", disuarakan oleh pembicara mana pun
            if self.phon is not None and (lang == "id" or rng.random() < 0.7):
                ids = []
                for sent in self.phon(text, "id"):
                    ids += v.phonemes_to_ids(sent)
                raw = v.synthesize_ids_to_raw(ids, speaker_id=spk, length_scale=ls, noise_scale=ns, noise_w=nw)
        except Exception:
            raw = b""
        if not raw:
            raw = b"".join(v.synthesize_stream_raw(text, speaker_id=spk, length_scale=ls, noise_scale=ns, noise_w=nw))
        x = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
        sr = v.config.sample_rate
        if sr != SR:
            g = math.gcd(sr, SR)
            x = signal.resample_poly(x, SR // g, sr // g).astype(np.float32)
        return trim(x)


def trim(x, thr=0.02):
    if len(x) == 0:
        return x
    e = np.convolve(np.abs(x), np.ones(160) / 160, mode="same")
    idx = np.where(e > thr * max(1e-4, e.max()))[0]
    if len(idx) == 0:
        return x
    return x[max(0, idx[0] - 800): min(len(x), idx[-1] + 800)]


def read_wav(path):
    with wave.open(path, "rb") as w:
        sr, ch, sw = w.getframerate(), w.getnchannels(), w.getsampwidth()
        data = w.readframes(w.getnframes())
    x = np.frombuffer(data, dtype=np.int16 if sw == 2 else np.uint8).astype(np.float32)
    x = x / 32768.0 if sw == 2 else (x - 128) / 128.0
    if ch > 1:
        x = x.reshape(-1, ch).mean(1)
    if sr != SR:
        g = math.gcd(sr, SR)
        x = signal.resample_poly(x, SR // g, sr // g).astype(np.float32)
    return trim(x)


# ------------------------------------------------------------------ augmentasi
def colored_noise(n, rng):
    kind = rng.choice(["white", "pink", "brown", "hum"])
    w = np.random.default_rng(rng.randrange(1 << 30)).standard_normal(n).astype(np.float32)
    if kind == "pink":
        w = signal.lfilter([0.049922035, -0.095993537, 0.050612699, -0.004408786], [1, -2.494956002, 2.017265875, -0.522189400], w)
    elif kind == "brown":
        w = np.cumsum(w); w -= np.convolve(w, np.ones(2000) / 2000, mode="same")
    elif kind == "hum":
        t = np.arange(n) / SR
        w = 0.3 * w + np.sin(2 * np.pi * rng.choice([50, 60, 100]) * t) + 0.5 * np.sin(2 * np.pi * rng.uniform(200, 900) * t)
    return (w / (np.std(w) + 1e-6)).astype(np.float32)


def reverb(x, rng):
    L = int(SR * rng.uniform(0.08, 0.5))
    ir = np.random.default_rng(rng.randrange(1 << 30)).standard_normal(L) * np.exp(-np.linspace(0, rng.uniform(4, 9), L))
    ir[0] = 1.0
    y = signal.fftconvolve(x, ir)[: len(x)]
    wet = rng.uniform(0.1, 0.5)
    return ((1 - wet) * x + wet * y / (np.max(np.abs(y)) + 1e-6) * np.max(np.abs(x))).astype(np.float32)


def bandlimit(x, rng):
    lo, hi = rng.uniform(60, 300), rng.uniform(3400, 7600)
    b, a = signal.butter(2, [lo / (SR / 2), hi / (SR / 2)], btype="band")
    return signal.lfilter(b, a, x).astype(np.float32)


def place(speech, rng, end_margin=(0, 3200), babble=None):
    """Taruh ucapan di klip 2 detik; akhir ucapan dekat ujung klip (seperti saat dideteksi langsung)."""
    clip = np.zeros(CLIP, dtype=np.float32)
    s = speech[-(CLIP - 400):] if len(speech) > CLIP - 400 else speech
    end = CLIP - rng.randrange(*end_margin)
    start = max(0, end - len(s))
    clip[start:start + len(s)] = s[: CLIP - start]
    return finish(clip, rng, babble)


def finish(clip, rng, babble=None):
    if rng.random() < 0.35:
        clip = reverb(clip, rng)
    if rng.random() < 0.5:
        clip = bandlimit(clip, rng)
    sp = np.sqrt(np.mean(clip ** 2)) + 1e-6
    if babble is not None and rng.random() < 0.25:
        b = babble[rng.randrange(len(babble))]
        b = np.resize(b, CLIP)
        clip = clip + b * sp / (np.sqrt(np.mean(b ** 2)) + 1e-6) * 10 ** (-rng.uniform(10, 25) / 20)
    if rng.random() < 0.75:
        nz = colored_noise(CLIP, rng)
        clip = clip + nz * sp * 10 ** (-rng.uniform(3, 30) / 20)
    peak = np.max(np.abs(clip)) + 1e-6
    clip = clip / peak * 10 ** (rng.uniform(-30, -2) / 20)
    return np.clip(clip, -1, 1).astype(np.float32)


def variants(phrase):
    v = {phrase, phrase.replace(" ", ", "), phrase + "!", phrase + "?"}
    if phrase.startswith("halo "):
        rest = phrase[5:]
        v |= {"hallo " + rest, "haloo " + rest, "helo " + rest, "alo " + rest}
    return sorted(v)


def negatives_text(phrase):
    w = phrase.split()
    first, last = w[0], w[-1]
    out = [first, last, first + " " + first, last + " " + last]
    out += [first + " " + n for n in NAMES_MIRIP]
    out += [s + " " + last for s in SAPA_LAIN]
    out += KATA_LAIN + KALIMAT
    return [t for t in out if t.strip() != phrase]


# ------------------------------------------------------------------ fitur & model
def features(F, clips, bs=64):
    x = (np.stack(clips) * 32767).astype(np.int16)
    out = []
    for i in range(0, len(x), 1024):
        e = F.embed_clips(x[i:i + 1024], batch_size=bs)
        out.append(e[:, -16:, :].astype(np.float16))
    return np.concatenate(out)


def export(model, path, meta):
    import torch
    layers = []
    for m in model:
        n = type(m).__name__
        if n == "Flatten":
            continue
        if n == "Linear":
            layers.append({"t": "linear", "in": m.in_features, "out": m.out_features,
                           "w": b64(m.weight.detach().numpy()), "b": b64(m.bias.detach().numpy())})
        elif n == "LayerNorm":
            layers.append({"t": "layernorm", "n": m.normalized_shape[0], "eps": m.eps,
                           "g": b64(m.weight.detach().numpy()), "b": b64(m.bias.detach().numpy())})
        elif n == "ReLU":
            layers.append({"t": "relu"})
    layers.append({"t": "sigmoid"})
    meta = dict(meta, input=[16, 96], layers=layers)
    with open(path, "w") as f:
        json.dump(meta, f)


def b64(a):
    return base64.b64encode(np.ascontiguousarray(a, dtype="<f4").tobytes()).decode()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--phrase", required=True)
    ap.add_argument("--out", default="out")
    ap.add_argument("--cache", default=os.path.expanduser("~/.cache/nona_wake"))
    ap.add_argument("--n_pos", type=int, default=3500)
    ap.add_argument("--n_neg", type=int, default=3000)
    ap.add_argument("--epochs", type=int, default=40)
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()
    phrase = a.phrase.strip().lower()
    slug = slugify(phrase)
    rng = random.Random(a.seed)
    os.makedirs(a.out, exist_ok=True)
    t0 = time.time()

    # 1. model fitur openWakeWord (onnx untuk pelatihan, tflite untuk aplikasi)
    fdir = os.path.join(a.cache, "features")
    for f in FEAT_FILES:
        fetch(FEAT_URL + f, os.path.join(fdir, f))
    from openwakeword.utils import AudioFeatures
    F = AudioFeatures(melspec_model_path=os.path.join(fdir, "melspectrogram.onnx"),
                      embedding_model_path=os.path.join(fdir, "embedding_model.onnx"), inference_framework="onnx")

    # 2. suara buatan
    tts = Tts(os.path.join(a.cache, "voices"))
    texts = variants(phrase)
    log("positif:", texts)
    pos_raw = []
    for i in range(a.n_pos):
        try:
            x = tts.say(rng.choice(texts), rng)
            if 0.25 * SR < len(x) < 1.9 * SR:
                pos_raw.append(x)
        except Exception as e:
            if i < 5:
                log("  tts gagal:", e)
        if i % 500 == 0:
            log(f"  positif {i}/{a.n_pos}")
    rec = sorted(glob.glob(os.path.join(os.path.dirname(__file__), "recordings", slug, "*.wav")))
    rec_raw = []
    for p in rec:
        try:
            rec_raw.append(read_wav(p))
        except Exception as e:
            log("  rekaman rusak", p, e)
    log(f"positif TTS: {len(pos_raw)}, rekaman pengguna: {len(rec_raw)}")

    neg_texts = negatives_text(phrase)
    neg_raw = []
    for i in range(a.n_neg):
        try:
            x = tts.say(rng.choice(neg_texts), rng)
            if len(x) > 0.15 * SR:
                neg_raw.append(x)
        except Exception:
            pass
        if i % 500 == 0:
            log(f"  negatif {i}/{a.n_neg}")

    # 3. klip 2 detik + augmentasi
    rng.shuffle(pos_raw)
    n_hold = max(50, len(pos_raw) // 10)
    pos_val_raw, pos_tr_raw = pos_raw[:n_hold], pos_raw[n_hold:]
    babble = [np.resize(x, CLIP) for x in neg_raw[:300]] or None
    pos_tr = [place(x, rng, babble=babble) for x in pos_tr_raw for _ in range(2)]
    pos_tr += [place(x, rng, babble=babble) for x in rec_raw for _ in range(20)]   # suara pengguna diperbanyak
    pos_val = [place(x, rng) for x in pos_val_raw] + [place(x, rng) for x in rec_raw for _ in range(3)]
    neg = [place(x, rng, end_margin=(0, 16000), babble=babble) for x in neg_raw]
    # potongan awal kata panggilan ("halo no…") & ucapan yang belum selesai → jangan bangun terlalu cepat
    for x in pos_tr_raw[: len(pos_tr_raw) // 2]:
        cut = x[: int(len(x) * rng.uniform(0.35, 0.7))]
        neg.append(place(cut, rng))
        # kata panggilan lalu masih bicara panjang (ujung klip bukan akhir panggilan)
        tail = neg_raw[rng.randrange(len(neg_raw))] if neg_raw else np.zeros(8000, np.float32)
        neg.append(place(np.concatenate([x, np.zeros(1600, np.float32), tail])[: CLIP - 400], rng, end_margin=(0, 800)))
    for _ in range(1500):
        neg.append(finish(colored_noise(CLIP, rng) * rng.uniform(0.001, 0.3), rng))
    log(f"klip: positif latih {len(pos_tr)}, positif uji {len(pos_val)}, negatif {len(neg)}")

    # 4. fitur
    Xp = features(F, pos_tr); Xpv = features(F, pos_val); Xn = features(F, neg)
    del pos_tr, pos_val, neg
    log("fitur:", Xp.shape, Xpv.shape, Xn.shape)

    # fitur umum openWakeWord (±11 jam) → negatif latih (80% awal) & uji salah-bangun (20% akhir)
    gen_tr, gen_val = None, None
    try:
        g = np.load(fetch(NEG_FEAT_URL, os.path.join(a.cache, "validation_set_features.npy")), mmap_mode="r")
        if g.ndim == 3:
            g = g.reshape(-1, g.shape[-1]) if g.shape[1] != 16 else g
        if g.ndim == 2:
            cut = int(len(g) * 0.8)
            idx = np.random.default_rng(1).choice(cut - 16, size=min(80000, cut - 16), replace=False)
            gen_tr = np.stack([g[i:i + 16] for i in idx]).astype(np.float16)
            gen_val = np.asarray(g[cut:], dtype=np.float16)
        else:
            cut = int(len(g) * 0.8)
            gen_tr = np.asarray(g[:min(cut, 80000)], dtype=np.float16)
            gen_val = None
        log("fitur umum:", None if gen_tr is None else gen_tr.shape, None if gen_val is None else gen_val.shape)
    except Exception as e:
        log("  fitur umum tidak tersedia, lanjut tanpa:", e)

    # 5. latih
    import torch
    from torch import nn
    torch.manual_seed(a.seed)
    negs = [Xn] + ([gen_tr] if gen_tr is not None else [])
    X = np.concatenate([Xp] + negs).astype(np.float32)
    y = np.concatenate([np.ones(len(Xp)), np.zeros(sum(len(n) for n in negs))]).astype(np.float32)
    w = np.where(y == 1, 1.0, len(Xp) / max(1, (y == 0).sum()) * 3.0).astype(np.float32)
    model = nn.Sequential(nn.Flatten(), nn.Linear(16 * 96, 64), nn.LayerNorm(64), nn.ReLU(),
                          nn.Linear(64, 64), nn.LayerNorm(64), nn.ReLU(), nn.Linear(64, 1))
    opt = torch.optim.AdamW(model.parameters(), lr=1e-3, weight_decay=1e-4)
    Xt, yt, wt = torch.from_numpy(X), torch.from_numpy(y), torch.from_numpy(w)
    n = len(X)
    for ep in range(a.epochs):
        perm = torch.randperm(n)
        tot = 0.0
        model.train()
        negw = 1.0 + 4.0 * ep / max(1, a.epochs - 1)          # makin lama makin keras pada salah bangun
        for i in range(0, n, 512):
            b = perm[i:i + 512]
            logit = model(Xt[b]).squeeze(1)
            ww = wt[b] * torch.where(yt[b] == 0, negw, 1.0)
            loss = (nn.functional.binary_cross_entropy_with_logits(logit, yt[b], reduction="none") * ww).mean()
            opt.zero_grad(); loss.backward(); opt.step()
            tot += loss.item() * len(b)
        if ep % 5 == 0 or ep == a.epochs - 1:
            log(f"  epoch {ep + 1}/{a.epochs} loss {tot / n:.4f}")

    # 6. pilih ambang: salah bangun ≤ 0,5×/jam pada fitur umum yang belum pernah dilihat
    model.eval()

    def score(arr):
        out = []
        with torch.no_grad():
            for i in range(0, len(arr), 4096):
                out.append(torch.sigmoid(model(torch.from_numpy(np.asarray(arr[i:i + 4096], dtype=np.float32))).squeeze(1)).numpy())
        return np.concatenate(out) if out else np.zeros(0)

    sp = score(Xpv)
    fa_scores, hours = None, 0.0
    if gen_val is not None and len(gen_val) > 16:
        idx = np.arange(0, len(gen_val) - 16)
        fa_scores = np.concatenate([score(np.stack([gen_val[j:j + 16] for j in idx[i:i + 20000]])) for i in range(0, len(idx), 20000)])
        hours = len(idx) * 0.08 / 3600
    sn = score(Xn)

    def fa_per_hour(th):
        if fa_scores is None:
            return float("nan")
        hits, last = 0, -100
        for i in np.where(fa_scores >= th)[0]:
            if i - last > 25:            # satu kejadian per 2 detik
                hits += 1
            last = i
        return hits / max(hours, 1e-6)

    best = 0.5
    for th in np.arange(0.3, 0.96, 0.025):
        if fa_scores is None or fa_per_hour(th) <= 0.5:
            best = float(th)
            break
    else:
        best = 0.95
    rec_ = float((sp >= best).mean()) if len(sp) else 0.0
    fa = fa_per_hour(best)
    log(f"HASIL {phrase}: ambang {best:.3f}, kena {rec_ * 100:.1f}% (uji), salah bangun {fa:.2f}/jam ({hours:.1f} jam uji), "
        f"negatif sintetis lolos {float((sn >= best).mean()) * 100:.2f}%")

    export(model, os.path.join(a.out, slug + ".json"), {
        "phrase": phrase, "slug": slug, "threshold": round(best, 3), "recall": round(rec_, 4),
        "fa_per_hour": None if math.isnan(fa) else round(fa, 3), "user_recordings": len(rec_raw),
        "trained": time.strftime("%Y-%m-%d %H:%M"), "minutes": round((time.time() - t0) / 60, 1)})
    for f in ("melspectrogram.tflite", "embedding_model.tflite"):
        import shutil
        shutil.copy(os.path.join(fdir, f), os.path.join(a.out, f))
    log("selesai:", os.path.join(a.out, slug + ".json"))


if __name__ == "__main__":
    main()
