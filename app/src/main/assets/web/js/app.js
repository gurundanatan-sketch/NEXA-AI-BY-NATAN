/* =========================================================================
   NONA AI BY NATAN — logika antarmuka
   Kotlin ⇄ JS: window.Android (NexaBridge.kt) dan window.NEXA.onEvent(...)
   ========================================================================= */
(function () {
  'use strict';

  // ---------------------------------------------------------------- bridge
  // Saat dibuka di browser biasa (pratinjau desain), pakai tiruan sederhana.
  const A = window.Android || mockBridge();
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));
  const esc = (t) => String(t ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  let S = {};        // pengaturan
  let status = {};   // status sistem
  let ttPaused = false;

  function toast(t, ms = 2600) {
    const el = $('#toast');
    el.textContent = t; el.classList.add('show');
    clearTimeout(toast._t); toast._t = setTimeout(() => el.classList.remove('show'), ms);
  }

  // ---------------------------------------------------------------- navigasi
  let page = 'home';
  // Riwayat halaman untuk tombol kembali: kembali = tutup yang terakhir dibuka saja
  const hist = [];
  const scrollOf = {};
  function go(p, fromBack) {
    if (p === 'live') { A.toggleLive(); return; }
    if (window.NEXA_GATE && window.NEXA_GATE(p)) return;   // izin awal / wajib login
    if (!fromBack && p !== page) {
      scrollOf[page] = $('#main').scrollTop;
      if (p === 'home' || p === 'onboard' || p === 'login') hist.length = 0;
      else if (hist.length && hist[hist.length - 1] === p) hist.pop();   // kembali ke halaman sebelumnya lewat tombol
      else if (!['onboard', 'login'].includes(page)) { hist.push(page); if (hist.length > 30) hist.shift(); }
    }
    page = p;
    $$('.page').forEach((el) => el.classList.toggle('active', el.id === 'page-' + p));
    $$('#nav button').forEach((b) => b.classList.toggle('on', b.dataset.go === p));
    $('#main').scrollTop = fromBack ? (scrollOf[p] || 0) : 0;
    if (p === 'control') { renderApps(); renderNotes(); }
    if (p === 'settings') loadSettings();
    if (p === 'tiktok') renderSfxSlots();
    if (window.NEXA_ONGO) window.NEXA_ONGO(p);
  }
  $$('[data-go]').forEach((b) => b.addEventListener('click', () => go(b.dataset.go)));

  // ---------------------------------------------------------------- pengaturan (data-pref)
  function loadSettings() {
    try { S = JSON.parse(A.getSettings()); } catch (e) { S = {}; }
    $$('[data-pref]').forEach((el) => {
      const k = el.dataset.pref, v = S[k];
      if (v === undefined) return;
      if (el.type === 'checkbox') el.checked = !!v; else el.value = v;
    });
    $('#rateVal').textContent = Number(S.tt_rate || 1).toFixed(2);
    $$('.aname').forEach((el) => (el.textContent = S.assistant_name || 'Nona'));
    $('#orbHint').innerHTML = `Ketuk orb untuk ngobrol, atau ucapkan <b>"${esc(S.assistant_name || 'Nona')}"</b>`;
    $('#ttUser').value = S.tt_username || '';
    labelToggles();
    renderTemplates();
    syncGeminiAuto();
    $('#keyWarn').style.display = S.gemini_key ? 'none' : '';
    renderSfxSlots();
  }

  // ---------------------------------------------------------------- suara Google Gemini
  function syncGeminiAuto() {
    if (S.gemini_voice_auto === false) save({ gemini_voice_auto: true });
    if ($('#gVoice')) $('#gVoice').value = S.voice_spec && S.voice_spec.startsWith('gemini:') ? S.voice_spec : 'gemini:' + (S.gemini_voice || 'Kore');
    if ($('#gLiveVoice')) $('#gLiveVoice').value = S.live_voice_spec && S.live_voice_spec.startsWith('gemini:') ? S.live_voice_spec : 'gemini:' + (S.gemini_voice || 'Kore');
  }
  $('#gVoice').addEventListener('change', (e) => {
    const v = e.target.value;
    save({ voice_spec: v, tts_voice: v.slice(7) }); toast(`Suara asisten: ${v.slice(7)} ✓`);
  });
  $('[data-pref="live_idle_sec"]').addEventListener('change', (e) => {
    save({ live_idle_sec: Number(e.target.value) });
    toast('Tidur otomatis disimpan ✓' + (status.live ? ' — berlaku saat Live dinyalakan lagi' : ''));
  });
  $('[data-pref="live_silence_ms"]').addEventListener('change', (e) => {
    save({ live_silence_ms: Number(e.target.value) });
    toast('Kecepatan jawab disimpan ✓' + (status.live ? ' — matikan & nyalakan Live lagi' : ''));
  });
  $('#gLiveVoice').addEventListener('change', (e) => {
    const v = e.target.value;
    save({ live_voice_spec: v, gemini_voice: v.slice(7) });
    toast(`Suara Live: ${v.slice(7)} ✓` + (status.live ? ' — matikan & nyalakan Live lagi' : ''));
  });
  // ---------------------------------------------------------------- kunci Gemini milik pengguna
  $('#keyPaste').addEventListener('click', () => {
    let t = ''; try { t = A.pasteText ? A.pasteText() : ''; } catch (e) { t = ''; }
    t = String(t || '').trim().replace(/\s+/g, '');
    if (!t) return toast('Salinan kosong — salin kunci dari AI Studio dulu');
    $('#gemKey').value = t; toast('Kunci ditempel ✓ — tekan Simpan & cek');
  });
  $('#keyShow').addEventListener('click', (e) => {
    const el = $('#gemKey'); el.type = el.type === 'password' ? 'text' : 'password';
    e.target.textContent = el.type === 'password' ? '👁 Lihat kunci' : '🙈 Sembunyikan';
  });
  const openKeyGuide = () => {
    go('settings');
    setTimeout(() => {
      const b = $('#setMenu [data-cat="tentang"]'); if (b) b.click();
      const d = $('#guideKey'); if (d) { d.open = true; d.scrollIntoView({ behavior: 'smooth' }); }
    }, 60);
  };
  $('#keyGuide').addEventListener('click', openKeyGuide);
  $('#homeGuide').addEventListener('click', openKeyGuide);
  $('#checkKeys').addEventListener('click', () => {
    const k = $('#gemKey').value.trim().replace(/\s+/g, '');
    save({ gemini_key: k }); $('#keyWarn').style.display = k ? 'none' : '';
    $('#keysResult').innerHTML = '<div class="hint">Menyimpan & mengecek…</div>'; A.checkKeys();
  });
  function renderKeys(d) {
    const names = { gemini: 'Gemini API key kamu', firebase: 'Akun & server NONA (Firebase)', tiktok: 'Kunci TikTok LIVE (dari pembuat)' };
    $('#keysResult').innerHTML = Object.keys(names).map((k) => {
      const v = d[k] || 'kosong';
      const ic = v === 'ok' ? '✅' : v === 'kosong' ? '⚪' : '❌';
      const txt = v === 'ok' ? 'tersambung' : v === 'kosong' ? (k === 'gemini' ? 'belum diisi' : 'belum login / belum diatur') : esc(v);
      return `<div class="hint" style="margin:4px 0">${ic} <b>${names[k]}</b> — ${txt}</div>`;
    }).join('');
  }
  $('#gVoiceTest').addEventListener('click', () => {
    toast('Membuat contoh suara…');
    A.previewVoice($('#gVoice').value || 'gemini:Kore', `Halo, aku ${S.assistant_name || 'Nona'}! Gimana kabarnya hari ini? Aku siap bantu kamu kapan aja.`);
  });

  // Aksesibilitas: setiap tombol nyala/mati dibaca TalkBack sebagai "sakelar" lengkap dengan namanya
  function labelToggles() {
    $$('.toggle input[type=checkbox]').forEach((el) => {
      el.setAttribute('role', 'switch');
      if (!el.getAttribute('aria-label')) {
        const row = el.closest('.switch');
        const t = row && row.querySelector('.t');
        const name = t ? (t.childNodes[0] ? t.childNodes[0].textContent.trim() : t.textContent.trim()) : '';
        if (name) el.setAttribute('aria-label', name);
      }
      const row = el.closest('.switch');
      const small = row && row.querySelector('.t small');
      if (small) { if (!small.id) small.id = 'sw' + Math.random().toString(36).slice(2, 8); el.setAttribute('aria-describedby', small.id); }
      el.setAttribute('aria-checked', el.checked ? 'true' : 'false');
      if (!el.dataset.ariaBound) { el.dataset.ariaBound = '1'; el.addEventListener('change', () => el.setAttribute('aria-checked', el.checked ? 'true' : 'false')); }
    });
  }
  labelToggles();
  document.addEventListener('change', labelToggles);

  function collect(scope = document) {
    const out = {};
    $$('[data-pref]', scope).forEach((el) => {
      const k = el.dataset.pref;
      out[k] = el.type === 'checkbox' ? el.checked : el.type === 'number' || el.type === 'range' ? Number(el.value) : el.value;
    });
    return out;
  }

  function save(partial) {
    Object.assign(S, partial);
    A.saveSettings(JSON.stringify(partial));
  }

  $('#saveSettings').addEventListener('click', () => { save(collect($('#page-settings'))); toast('Pengaturan disimpan ✓'); loadSettings(); });
  // Pengaturan TikTok tersimpan otomatis saat diubah
  $('#page-tiktok').addEventListener('change', (e) => {
    if (e.target.dataset.pref) save({ [e.target.dataset.pref]: e.target.type === 'checkbox' ? e.target.checked : e.target.type === 'number' || e.target.type === 'range' ? Number(e.target.value) : e.target.value });
  });
  $('#page-tiktok').addEventListener('change', (e) => { if (e.target.dataset.pref && e.target.dataset.pref.startsWith('tt_sfx')) renderSfxSlots(); });
  $('#directorCheck').addEventListener('click', () => { toast('Sutradara melihat layar…'); A.directorCheck && A.directorCheck(); });
  $('[data-pref="tt_rate"]').addEventListener('input', (e) => ($('#rateVal').textContent = Number(e.target.value).toFixed(2)));

  // ---------------------------------------------------------------- status
  function renderStatus() {
    const items = [
      ['apiKey', 'Gemini API key (milikmu)', () => { go('settings'); setTimeout(() => { const b = $('#setMenu [data-cat="kunci"]'); if (b) b.click(); }, 50); }],
      ['mic', 'Izin mikrofon', () => A.requestPermissions()],
      ['accessibility', 'Kontrol layar (Aksesibilitas)', () => A.openSetting('accessibility')],
      ['notifications', 'Baca & balas chat (Akses notifikasi)', () => A.openSetting('notifications')],
      ['phone', 'Angkat/tolak telepon', () => A.requestPermissions()],
      ['battery', 'Tetap aktif di latar belakang', () => A.openSetting('battery')],
    ];
    const box = $('#statusList');
    box.innerHTML = '';
    let ok = 0;
    items.forEach(([k, label, fn]) => {
      const on = !!status[k]; if (on) ok++;
      const row = document.createElement('div');
      row.className = 's';
      row.innerHTML = `<i class="dot ${on ? 'ok' : ''}"></i><span>${label}</span>` +
        (on ? '<span class="tag ok auto" style="flex:0">AKTIF</span>' : '<button class="btn ghost sm auto">Aktifkan</button>');
      if (!on) row.querySelector('button').addEventListener('click', fn);
      box.appendChild(row);
    });
    $('#readyTag').textContent = `${ok}/${items.length}`;
    $('#readyTag').className = 'tag ' + (ok === items.length ? 'ok' : 'warn');
    $('#wakeToggle').checked = !!status.wake || !!S.wake_enabled;
    setLive(!!status.live);
    setTikTok(!!status.tiktok);
    if (status.version) $('#verText').textContent = `NONA AI BY NATAN · v${status.version}`;
  }

  function setLive(on) {
    $('#orb').classList.toggle('live', on);
    $('#orbLabel').textContent = on ? 'MENDENGAR' : 'KETUK';
    $('#orbHint').innerHTML = on ? 'Silakan bicara — kamu bisa <b>menyela</b> kapan saja. Ketuk lagi untuk berhenti.'
      : `Ketuk orb untuk ngobrol, atau ucapkan <b>"${esc(S.assistant_name || 'Nona')}"</b>`;
    $('#liveTag').style.display = on ? '' : 'none';
    $('#liveTag').className = 'tag live';
    $$('#nav .center').forEach((b) => b.classList.toggle('on', on));
  }

  $('#orb').addEventListener('click', () => A.toggleLive());
  $('#wakeToggle').addEventListener('change', (e) => { A.setWake(e.target.checked); toast(e.target.checked ? `Ucapkan "${S.assistant_name || 'Nona'}" untuk memanggil` : 'Panggil-suara dimatikan'); });
  $('#permBtn').addEventListener('click', () => A.requestPermissions());
  $$('[data-open]').forEach((b) => b.addEventListener('click', () => A.openSetting(b.dataset.open)));
  $$('[data-url]').forEach((a) => a.addEventListener('click', (e) => { e.preventDefault(); A.openUrl(a.dataset.url); }));


  // ---------------------------------------------------------------- aksi cepat
  $$('[data-quick]').forEach((b) => b.addEventListener('click', () => {
    const r = A.quick(b.dataset.quick, '');
    const out = $('#quickOut');
    if (['device', 'screen', 'notifications'].includes(b.dataset.quick) || r.startsWith('GAGAL')) {
      out.style.display = ''; out.textContent = r;
    } else toast(r.replace(/^OK: /, ''));
  }));

  // ---------------------------------------------------------------- log & chat
  function addHomeLog(text) {
    const box = $('#homeLog');
    if (box.querySelector('.empty')) box.innerHTML = '';
    const el = document.createElement('div');
    el.className = 'ev';
    const ic = text.startsWith('Kamu') ? '🗣️' : text.startsWith('🔧') ? '🛠️' : /^(Nona|Lunara|\w+):/.test(text) ? '✨' : '•';
    el.innerHTML = `<span class="ic">${ic}</span><div class="b">${esc(text)}</div>`;
    box.prepend(el);
    while (box.children.length > 40) box.lastChild.remove();
  }

  function addChat(kind, text) {
    const el = document.createElement('div');
    el.className = 'msg ' + kind;
    el.textContent = text;
    $('#chat').appendChild(el);
    if (page === 'chat') $('#main').scrollTop = $('#main').scrollHeight;
  }

  function onLog(text) {
    addHomeLog(text);
    const name = (S.assistant_name || 'Nona');
    if (/^Kamu( \(ketik\))?:/.test(text)) addChat('me', text.replace(/^Kamu( \(ketik\))?:\s*/, ''));
    else if (text.startsWith(name + ':') || text.startsWith('Nona:')) addChat('ai', text.replace(/^[^:]+:\s*/, ''));
    else if (!text.startsWith('Perintah:') && !text.startsWith('Jawaban:')) addChat('sys', text);
  }

  function sendChat(t) {
    t = (t ?? $('#chatInput').value).trim();
    if (!t) return;
    $('#chatInput').value = '';
    if (!status.live) addChat('me', t);
    A.sendText(t);
  }
  $('#chatSend').addEventListener('click', () => sendChat());
  $('#chatInput').addEventListener('keydown', (e) => { if (e.key === 'Enter') sendChat(); });
  $('#dictate').addEventListener('click', () => A.dictate());
  $$('[data-say]').forEach((c) => c.addEventListener('click', () => { go('chat'); sendChat(c.dataset.say); }));

  // ---------------------------------------------------------------- TikTok LIVE
  const TT = [
    ['follow', '💜', 'Follow', 'Saat ada yang follow'],
    ['like', '❤️', 'Tap-tap layar', 'Like digabung per orang'],
    ['gift', '🎁', 'Hadiah', 'Nama hadiah, jumlah & koin'],
    ['share', '🔁', 'Membagikan live', ''],
    ['guest', '🙋', 'Permintaan naik live', 'Permintaan gabung sebagai tamu'],
    ['join', '👋', 'Masuk live', 'Penonton baru bergabung'],
    ['chat', '💭', 'Komentar', 'Membacakan komentar'],
  ];
  const testType = { guest: 'guest_request' };

  function renderTemplates() {
    const box = $('#tplList');
    box.innerHTML = '';
    TT.forEach(([k, ic, title, desc]) => {
      const d = document.createElement('details');
      d.className = 'tpl';
      d.innerHTML = `<summary><span class="ic">${ic}</span><span>${title}${desc ? `<br><small class="hint" style="margin:0">${desc}</small>` : ''}</span>
          <label class="toggle" onclick="event.stopPropagation()"><input type="checkbox" data-pref="tt_on_${k}"><span></span></label></summary>
        <textarea data-pref="tt_tpl_${k}"></textarea>
        <div class="row mt"><button class="btn ghost sm" data-test="${testType[k] || k}">▶ Coba</button></div>`;
      box.appendChild(d);
      d.querySelector(`[data-pref="tt_on_${k}"]`).checked = !!S['tt_on_' + k];
      d.querySelector(`[data-pref="tt_tpl_${k}"]`).value = S['tt_tpl_' + k] || '';
      d.querySelector('[data-test]').addEventListener('click', (e) => {
        save(collect($('#page-tiktok')));
        A.tiktokTest(e.target.dataset.test);
      });
    });
  }

  function setTikTok(on) {
    const t = $('#ttTag');
    t.textContent = on ? 'TERSAMBUNG' : 'Terputus';
    t.className = 'tag ' + (on ? 'live' : '');
  }

  $('#ttConnect').addEventListener('click', () => {
    const u = $('#ttUser').value.trim().replace(/^@/, '');
    if (!u) return toast('Isi username TikTok dulu');
    toast(String(A.tiktokConnect(u) || '').replace(/^OK: /, ''));
  });
  $('#ttDisconnect').addEventListener('click', () => { A.tiktokDisconnect(); setTikTok(false); });
  $('#ttPause').addEventListener('click', (e) => {
    ttPaused = !ttPaused; A.tiktokPause(ttPaused);
    e.target.textContent = ttPaused ? '▶ Lanjut baca' : '⏸ Jeda baca';
  });

  const TT_ICON = { follow: '💜', like: '❤️', gift: '🎁', share: '🔁', guest_request: '🙋', join: '👋', chat: '💭', ai_answer: '🤖', info: 'ℹ️', error: '⚠️', connected: '🟢', disconnected: '🔌', stream_end: '🏁' };

  function onTikTok(ev) {
    if (ev.type === 'stats') return renderStats(ev.stats || {});
    if (ev.type === 'connected') setTikTok(true);
    if (ev.type === 'disconnected' || ev.type === 'stream_end') setTikTok(false);
    if (ev.type === 'hello') return;
    const feed = $('#ttFeed');
    if (feed.querySelector('.empty')) feed.innerHTML = '';
    const u = ev.user || {};
    let line = '';
    switch (ev.type) {
      case 'follow': line = `<b>${esc(u.nickname)}</b> follow`; break;
      case 'like': line = `<b>${esc(u.nickname)}</b> tap layar ${ev.likeCount}×`; break;
      case 'gift': { const g = ev.gift || {}; line = `<b>${esc(u.nickname)}</b> kirim ${g.count}× ${esc(g.name)} · ${g.totalCoins} koin`; break; }
      case 'share': line = `<b>${esc(u.nickname)}</b> membagikan live`; break;
      case 'guest_request': line = `<b>${esc(u.nickname)}</b> minta naik live`; break;
      case 'join': line = `<b>${esc(u.nickname)}</b> masuk`; break;
      case 'chat': line = `<b>${esc(u.nickname)}</b>: ${esc(ev.comment)}`; break;
      case 'ai_answer': line = 'Jawaban AI'; break;
      default: line = esc(ev.message || ev.type);
    }
    const el = document.createElement('div');
    el.className = 'ev ' + ev.type;
    el.innerHTML = `<span class="ic">${TT_ICON[ev.type] || '•'}</span><div class="b">${line}${ev.sfx ? ' 🎵' : ''}${ev.speech ? `<small>🗣️ ${esc(ev.speech)}</small>` : ''}</div>`;
    feed.prepend(el);
    while (feed.children.length > 80) feed.lastChild.remove();
    if (ev.type === 'info' || ev.type === 'error') toast(ev.message || '');
  }

  function renderStats(s) {
    const set = (id, v) => ($('#' + id).textContent = Number(v || 0).toLocaleString('id-ID'));
    set('sViewers', s.viewers); set('sFollows', s.follows); set('sLikes', s.likes);
    set('sCoins', s.coins); set('sShares', s.shares); set('sGuests', s.guests);
    const top = s.topGifters || [];
    $('#topGifters').innerHTML = top.length
      ? top.map((t, i) => `<div class="voice-item"><b style="color:var(--amber)">#${i + 1}</b><span>${esc(t.nickname)}</span><span class="tag">${t.coins} koin</span></div>`).join('')
      : '<div class="empty">Belum ada hadiah</div>';
  }

  // ---------------------------------------------------------------- TikTok: sound effect (katalog myinstants dari Firebase)
  const SFX_SLOTS = [
    ['follow', '💜', 'Follow'], ['like', '❤️', 'Tap-tap layar'], ['gift', '🎁', 'Hadiah'],
    ['gift_big', '💎', 'Hadiah besar'], ['share', '🔁', 'Share'], ['guest', '🙋', 'Minta naik live'],
    ['join', '👋', 'Masuk live'], ['chat', '💭', 'Komentar'],
  ];
  const sfxVal = (k) => { try { return JSON.parse(S['tt_sfx_' + k] || 'null'); } catch (e) { return null; } };
  function renderSfxSlots() {
    const box = $('#sfxSlots'); if (!box) return;
    box.innerHTML = SFX_SLOTS.map(([k, ic, t]) => {
      const v = sfxVal(k);
      return `<div class="voice-item sfx-slot"><span>${ic} <b>${t}</b><br><small class="hint" style="margin:0">${v ? '🔊 ' + esc(v.n) : 'Tanpa sound'}</small></span>
        ${v ? `<button class="btn ghost sm auto" data-sfxplay="${esc(v.u)}" aria-label="Dengar sound ${t}">▶</button>
        <button class="btn ghost sm auto" data-sfxclear="${k}" aria-label="Hapus sound ${t}">✕</button>` : ''}
        <button class="btn sm auto" data-sfxpick="${k}" aria-label="Pilih sound untuk ${t}">Pilih</button></div>`;
    }).join('');
    $$('[data-sfxplay]', box).forEach((b) => b.addEventListener('click', () => A.sfxPreview(b.dataset.sfxplay)));
    $$('[data-sfxclear]', box).forEach((b) => b.addEventListener('click', () => { save({ ['tt_sfx_' + b.dataset.sfxclear]: '' }); renderSfxSlots(); }));
    $$('[data-sfxpick]', box).forEach((b) => b.addEventListener('click', () => openSfxPicker(b.dataset.sfxpick)));
    $('#sfxVolVal').textContent = S.tt_sfx_vol ?? 80;
  }
  $('[data-pref="tt_sfx_vol"]').addEventListener('input', (e) => ($('#sfxVolVal').textContent = e.target.value));

  let sfxSlot = 'follow', SFX_CATS = [], sfxShown = 60, sfxWeb = null;
  function openSfxPicker(slot) {
    sfxSlot = slot;
    const t = (SFX_SLOTS.find((x) => x[0] === slot) || [])[2] || slot;
    $('#sfxFor').textContent = t;
    sfxWeb = null; sfxShown = 60;
    go('sfx');
    if (SFX_CATS.length) renderSfxList(); else loadSfxCatalog(false);
  }
  async function loadSfxCatalog(force) {
    $('#sfxInfo').textContent = 'Memuat katalog sound dari server…';
    const r = await (window.NEXA_FB ? window.NEXA_FB('sounds', { force: !!force }) : Promise.resolve({ ok: false, data: { error: 'Belum siap' } }));
    if (!r.ok) {
      SFX_CATS = [];
      $('#sfxInfo').innerHTML = `⚠️ ${esc((r.data && r.data.error) || 'Gagal memuat')} — gunakan <b>🌐 Cari di myinstants</b>.`;
      $('#sfxList').innerHTML = ''; return;
    }
    SFX_CATS = r.data.cats || [];
    $('#sfxCat').innerHTML = '<option value="">Semua kategori</option>' +
      SFX_CATS.map((c) => `<option value="${esc(c.id)}">${esc(c.name)} (${(c.items || []).length})</option>`).join('');
    renderSfxList();
  }
  function sfxItems() {
    if (sfxWeb) return sfxWeb;
    const cat = $('#sfxCat').value, q = $('#sfxQ').value.trim().toLowerCase();
    let all = [];
    SFX_CATS.forEach((c) => { if (!cat || c.id === cat) all = all.concat(c.items || []); });
    if (q) all = all.filter((x) => String(x.n).toLowerCase().includes(q));
    const seen = new Set();
    return all.filter((x) => (seen.has(x.u) ? false : seen.add(x.u)));
  }
  function renderSfxList() {
    const items = sfxItems();
    const total = SFX_CATS.reduce((n, c) => n + (c.items || []).length, 0);
    $('#sfxInfo').textContent = sfxWeb ? `${items.length} hasil dari myinstants` :
      total ? `${items.length} sound ditemukan (katalog: ${total} sound)` : 'Katalog masih kosong — pembuat aplikasi perlu menjalankan isi_sound.sh. Pakai 🌐 Cari di myinstants.';
    $('#sfxList').innerHTML = items.slice(0, sfxShown).map((x, i) => `<div class="voice-item">
      <span>🔊 ${esc(x.n)}</span>
      <button class="btn ghost sm auto" data-sp="${i}" aria-label="Dengar ${esc(x.n)}">▶</button>
      <button class="btn sm auto" data-su="${i}" aria-label="Pakai ${esc(x.n)}">Pakai</button></div>`).join('') ||
      '<div class="empty">Tidak ada sound yang cocok</div>';
    $('#sfxMore').style.display = items.length > sfxShown ? '' : 'none';
    $$('[data-sp]', $('#sfxList')).forEach((b) => b.addEventListener('click', () => A.sfxPreview(items[Number(b.dataset.sp)].u)));
    $$('[data-su]', $('#sfxList')).forEach((b) => b.addEventListener('click', () => {
      const x = items[Number(b.dataset.su)];
      save({ ['tt_sfx_' + sfxSlot]: JSON.stringify({ n: x.n, u: x.u }) });
      A.sfxStop(); toast(`Sound dipakai: ${x.n} ✓`);
      go('tiktok'); renderSfxSlots();
    }));
  }
  let sfxT = null;
  $('#sfxQ').addEventListener('input', () => { clearTimeout(sfxT); sfxT = setTimeout(() => { sfxWeb = null; sfxShown = 60; renderSfxList(); }, 250); });
  $('#sfxCat').addEventListener('change', () => { sfxWeb = null; sfxShown = 60; renderSfxList(); });
  $('#sfxMore').addEventListener('click', () => { sfxShown += 60; renderSfxList(); });
  $('#sfxReload').addEventListener('click', () => loadSfxCatalog(true));
  $('#sfxWeb').addEventListener('click', async () => {
    const q = $('#sfxQ').value.trim();
    if (!q) return toast('Tulis kata kunci dulu (mis. vine boom)');
    $('#sfxInfo').textContent = 'Mencari di myinstants…';
    const r = await window.NEXA_FB('sound_search', { q });
    if (!r.ok) { $('#sfxInfo').textContent = '⚠️ ' + ((r.data && r.data.error) || 'Gagal mencari'); return; }
    sfxWeb = r.data.items || []; sfxShown = 60; renderSfxList();
  });

  // ---------------------------------------------------------------- Kontrol
  $('#volRange').addEventListener('change', (e) => toast(A.quick('volume', e.target.value).replace(/^OK: /, '')));
  $('#alarmSet').addEventListener('click', () => toast(A.quick('alarm', $('#alarmTime').value || '06:00')));
  $('#timerSet').addEventListener('click', () => toast(A.quick('timer', String(Math.round(Number($('#timerMin').value || 1) * 60)))));
  let appsCache = null;
  function renderApps() {
    if (!appsCache) { try { appsCache = JSON.parse(A.apps()); } catch (e) { appsCache = []; } }
    const q = $('#appSearch').value.toLowerCase();
    $('#appList').innerHTML = appsCache.filter((a) => a.name.toLowerCase().includes(q)).slice(0, 60)
      .map((a) => `<div class="a" data-app="${esc(a.pkg)}"><span>${esc(a.name)}</span><span>›</span></div>`).join('');
    $$('[data-app]').forEach((el) => el.addEventListener('click', () => toast(A.quick('open_app', el.dataset.app))));
  }
  $('#appSearch').addEventListener('input', renderApps);

  function getNotes() { try { return JSON.parse(A.notes()); } catch (e) { return []; } }
  function renderNotes() {
    const n = getNotes();
    $('#notes').innerHTML = n.length ? n.map((x, i) => `<div class="voice-item"><span>${esc(x.text)}<br><small class="hint" style="margin:0">${esc(x.time)}</small></span><button class="btn ghost sm auto" data-ndel="${i}">✓</button></div>`).reverse().join('')
      : '<div class="empty">Belum ada catatan</div>';
    $$('[data-ndel]').forEach((b) => b.addEventListener('click', () => { const arr = getNotes(); arr.splice(Number(b.dataset.ndel), 1); A.saveNotes(JSON.stringify(arr)); renderNotes(); }));
  }
  $('#noteAdd').addEventListener('click', () => {
    const t = $('#noteInput').value.trim(); if (!t) return;
    const arr = getNotes();
    arr.push({ time: new Date().toLocaleString('id-ID', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' }), text: t });
    A.saveNotes(JSON.stringify(arr)); $('#noteInput').value = ''; renderNotes();
  });

  // Urutan bagian lipat (<details>) yang dibuka, untuk tombol kembali
  const openDetails = [];
  document.addEventListener('toggle', (e) => {
    const d = e.target;
    if (!(d instanceof HTMLDetailsElement)) return;
    const i = openDetails.indexOf(d); if (i >= 0) openDetails.splice(i, 1);
    if (d.open) openDetails.push(d);
  }, true);

  // ---------------------------------------------------------------- event dari Kotlin
  window.NEXA = {
    onEvent(raw) {
      let ev; try { ev = typeof raw === 'string' ? JSON.parse(raw) : raw; } catch (e) { return; }
      const d = ev.data || {};
      switch (ev.type) {
        case 'status': status = d; renderStatus(); if (window.NEXA_STATUS) window.NEXA_STATUS(d); break;
        case 'log': onLog(ev.text || ''); break;
        case 'live': status.live = ev.on; setLive(ev.on); break;
        case 'tiktok': onTikTok(d); break;
        case 'dictation': if (ev.text) sendChat(ev.text); break;
        case 'toast': toast(d.text || ''); break;
        case 'keys': renderKeys(d); break;
        case 'api': if (window.NEXA_EXT) window.NEXA_EXT(ev); break;
        case 'busy': toast(d.text || '…'); break;
        default: if (window.NEXA_EXT) window.NEXA_EXT(ev);
      }
    },
    back() {
      if (page === 'onboard' || page === 'login') return false;
      // 1. tutup bagian lipat (tutorial, dll.) yang terakhir dibuka di halaman ini
      const det = openDetails.filter((d) => d.open && d.closest('.page.active'));
      if (det.length) { const d = det[det.length - 1]; d.open = false; const s = d.querySelector('summary'); if (s) s.focus(); return true; }
      // 2. tutup kategori pengaturan / tampilan di dalam halaman (account.js)
      if (window.NEXA_BACK_EXT && window.NEXA_BACK_EXT(page)) return true;
      // 3. kembali ke halaman sebelumnya
      if (page === 'sfx') A.sfxStop();
      while (hist.length && hist[hist.length - 1] === page) hist.pop();
      if (hist.length) { go(hist.pop(), true); return true; }
      if (page !== 'home') { go('home', true); return true; }
      return false;   // di Beranda: aplikasi ke latar belakang
    },
  };

  // ---------------------------------------------------------------- untuk js/account.js
  window.NEXA_UI = { A, $, $$, esc, toast, go, save, collect, loadSettings, renderStatus, sendChat: (t) => sendChat(t), get S() { return S; }, get page() { return page; }, get status() { return status; } };

  // ---------------------------------------------------------------- mulai
  loadSettings();
  try { status = JSON.parse(A.getStatus()); } catch (e) { status = {}; }
  renderStatus();
  addChat('sys', 'Halo! Aku ' + (S.assistant_name || 'Nona') + '. Ketik atau tekan 🎙️ untuk mulai.');

  // ---------------------------------------------------------------- tiruan untuk pratinjau browser
  function mockBridge() {
    const st = { gemini_key: '', assistant_name: 'Nona', wake_words: 'nexa', gemini_voice: 'Kore', tt_rate: 1.05, tt_sfx_on: true, tt_sfx_vol: 80, tt_sfx_max_sec: 6, tt_sfx_big_coins: 100,
      tt_sfx_follow: '{"n":"Vine Boom","u":"x.mp3"}', tt_on_follow: true, tt_on_like: true, tt_on_gift: true,
      tt_tpl_follow: 'Terima kasih {nama} sudah follow!', tt_tpl_like: 'Makasih {nama} tap-tapnya!', tt_tpl_gift: 'Terima kasih {nama} untuk {jumlah} {hadiah}!',
      tt_min_coins: 1, tt_like_min: 15, tt_cooldown_sec: 30, onboarded: /onboard/.test(location.hash) ? false : true, fb_configured: true, premium_enabled: false, session: /login/.test(location.hash) ? '' : 'u1',
      account: /login/.test(location.hash) ? '' : '{"uid":"u1","login":"natan@gmail.com","name":"Natan"}' };
    const noop = () => 'OK';
    const fbMock = { sounds: { cats: [{ id: 'memes', name: 'Meme', items: [{ n: 'Vine Boom', u: 'a.mp3' }, { n: 'Bruh', u: 'b.mp3' }, { n: 'Wow', u: 'c.mp3' }] }, { id: 'sfx', name: 'Sound effects', items: [{ n: 'Tepuk tangan', u: 'd.mp3' }] }] } };
    return { getSettings: () => JSON.stringify(st), saveSettings: (j) => Object.assign(st, JSON.parse(j)), getStatus: () => JSON.stringify({ apiKey: false, mic: true, accessibility: true, notifications: false, phone: false, battery: false, version: '8.0.0' }),
      openSetting: noop, requestPermissions: noop, toggleLive: () => window.NEXA.onEvent(JSON.stringify({ type: 'live', on: !$('#orb').classList.contains('live') })),
      setWake: noop, sendText: noop, stopAgent: noop, dictate: noop, testVoice: noop, quick: () => 'OK: contoh', apps: () => '[{"name":"YouTube","pkg":"x"},{"name":"WhatsApp","pkg":"y"}]',
      notes: () => '[]', saveNotes: noop, tiktokConnect: () => 'OK: menyambung', tiktokDisconnect: noop, tiktokTest: noop, tiktokPause: noop, tiktokStats: () => '',
      openUrl: noop, previewVoice: noop, checkKeys: noop, sfxPreview: noop, sfxStop: noop, pasteText: () => '', setOnboarded: () => (st.onboarded = true),
      permStatus: () => '{"overlay":false,"mic":true,"runtime":false,"accessibility":false,"notifications":false,"battery":false,"sdk":34}',
      deviceId: () => 'A1B2C3D4E5F6', directorCheck: noop, checkUpdate: noop, scriptureApps: () => JSON.stringify({ alkitab: [{ label: 'Alkitab', pkg: 'yuku.alkitab' }], quran: [{ label: "Qur'an Kemenag", pkg: 'id.kemenag.quran' }], hadits: [{ label: 'Ensi Hadits', pkg: 'id.ensi.hadits' }] }), wakeInfo: () => JSON.stringify({ engine: true, active: 'Model terlatih "halo nona" (tanpa bip)', models: [{ slug: 'halo_nona', phrase: 'halo nona', recall: 0.93 }, { slug: 'halo_bima', phrase: 'halo bima', recall: 0.9 }], personal: { samples: 3, ready: false } }), wakeRecord: noop, wakeBuild: noop, wakeExport: noop, wakeClear: noop, wakeTest: noop, restartWake: noop, libraryList: () => '[{"id":"b1","title":"The Deception of Allah Volume 1","author":"Christian Prince","pages":878,"words":210000}]', libraryAdd: noop, libraryUpdate: noop, libraryRemove: noop, liveStart: noop, premiumAllowed: () => true, isOwner: () => false, premiumCheck: () => '{"invalid":true}',
      fb: (id, action) => setTimeout(() => window.NEXA.onEvent({ type: 'api', data: { id, ok: !!fbMock[action], status: 200, data: fbMock[action] || { error: 'pratinjau' } } }), 50) };
  }
})();
