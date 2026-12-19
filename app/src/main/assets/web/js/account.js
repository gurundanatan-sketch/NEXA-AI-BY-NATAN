/* =========================================================================
   NONA AI BY NATAN — Izin awal, Login (Firebase: email / Google), Akun,
   Saran & masukan, Premium (sementara nonaktif), Pengaturan berkategori.
   Memakai window.NEXA_UI dari app.js dan Android.fb(...) (NexaBridge.kt).
   ========================================================================= */
(function () {
  'use strict';
  const U = window.NEXA_UI;
  if (!U) return;
  const { A, $, $$, esc, toast, go, save } = U;
  const S = () => U.S;

  const PRICE = 'Rp50.000';
  const BANK = 'BNI 2117806403 a.n. Natanel Liaha';
  const WA = '6285176894962';

  // ------------------------------------------------------------------ panggilan Firebase (lewat Kotlin)
  const pending = {};
  let seq = 0;
  function fb(action, body) {
    return new Promise((resolve) => {
      const id = 'f' + ++seq;
      pending[id] = resolve;
      try { A.fb(id, action, body ? JSON.stringify(body) : ''); } catch (e) { delete pending[id]; resolve({ ok: false, data: { error: e.message } }); }
      setTimeout(() => { if (pending[id]) { delete pending[id]; resolve({ ok: false, data: { error: 'Server tidak menjawab. Cek internet.' } }); } }, action === 'google' ? 180000 : 45000);
    });
  }
  window.NEXA_FB = fb;
  window.NEXA_EXT = (ev) => {
    if (ev.type !== 'api') return;
    const d = ev.data || {};
    const fn = pending[d.id];
    if (fn) { delete pending[d.id]; fn(d); }
  };
  const errText = (r) => (r && r.data && r.data.error) || 'Gagal terhubung ke server';

  // ------------------------------------------------------------------ status akun
  function account() { try { return JSON.parse(S().account || 'null'); } catch (e) { return null; } }
  const loggedIn = () => !!(S().session && account());
  let skipLogin = false;
  const needLogin = () => !!S().fb_configured && !loggedIn() && !skipLogin;
  const premiumOn = () => !!S().premium_enabled;
  const isOwner = () => loggedIn() && (!!S().fb_owner || (() => { try { return !!A.isOwner(); } catch (e) { return false; } })());

  const today = () => Math.floor(Date.now() / 86400000);
  function codeInfo() {
    try { const i = JSON.parse(A.premiumCheck(S().premium_code || '')); return i.invalid ? null : i; } catch (e) { return null; }
  }
  function premiumOK() {
    if (!premiumOn()) return true;                  // Premium sementara dinonaktifkan → semua gratis
    if (!S().premium_secret_set) return true;
    try { return !!A.premiumAllowed(); } catch (e) { return false; }
  }
  function tierLabel() {
    if (!loggedIn()) return ['BELUM LOGIN', ''];
    if (isOwner()) return ['PEMBUAT', 'ok', 'selamanya'];
    if (!premiumOn()) return ['GRATIS', 'ok'];
    const c = codeInfo();
    if (!c) return ['GRATIS', ''];
    if (c.expired || (c.exp !== 0 && c.exp < today())) return ['PREMIUM HABIS', 'warn'];
    const until = c.exp === 0 ? 'selamanya' : 's/d ' + new Date(c.exp * 86400000).toLocaleDateString('id-ID');
    return [c.tier === 'G' ? 'PREMIUM (HADIAH)' : 'PREMIUM', 'ok', until];
  }

  function avatarHtml(acc) {
    if (acc && acc.photo) return `<img src="${esc(acc.photo)}" alt="Foto profil">`;
    const n = (acc && (acc.name || acc.login) || '?').trim();
    return acc ? esc(n.charAt(0).toUpperCase()) : '👤';
  }
  function storeLogin(session, profile) {
    save({ session, account: JSON.stringify(profile), user_name: profile.name || '' });
  }
  function storeProfile(profile) {
    save({ account: JSON.stringify(profile), user_name: profile.name || '' });
  }

  // ------------------------------------------------------------------ gerbang: izin awal → login
  const GATE_PAGES = ['onboard', 'login'];
  window.NEXA_GATE = (p) => {
    if (GATE_PAGES.includes(p)) return false;
    if (!S().onboarded) { go('onboard'); return true; }
    if (needLogin()) { go('login'); return true; }
    return false;
  };

  // ------------------------------------------------------------------ layar izin
  const PERMS = [
    ['runtime', '🎤', 'Mikrofon, telepon, notifikasi & Bluetooth', 'Mendengar suaramu, angkat telepon, kirim pemberitahuan, headset', () => A.requestPermissions()],
    ['overlay', '🪟', 'Tampil di atas aplikasi lain', 'Agar Nona bisa dipanggil dari aplikasi mana saja', () => A.openSetting('overlay')],
    ['accessibility', '♿', 'Aksesibilitas (kontrol layar)', 'Membaca layar, klik, ketik, scroll — wajib untuk kontrol HP', () => (A.openAccessibilityComponent ? A.openAccessibilityComponent() : A.openSetting('accessibility'))],
    ['notifications', '💬', 'Akses notifikasi', 'Membaca & membalas chat, tahu ada telepon masuk', () => A.openSetting('notifications')],
    ['battery', '🔋', 'Abaikan hemat baterai', 'Agar Nona tetap aktif di latar belakang', () => A.openSetting('battery')],
    ['assistant', '🧭', 'Asisten default (opsional)', 'Tahan tombol Home/Power untuk memanggil Nona', () => A.openSetting('assistant')],
  ];
  let perm = {};
  function readPerms() { try { perm = JSON.parse(A.permStatus()); } catch (e) { perm = {}; } return perm; }
  function renderOnb() {
    readPerms();
    const done = PERMS.filter(([k]) => k !== 'assistant' && perm[k]).length;
    $('#onbList').innerHTML = `<h3>🛡️ Izin <span class="tag ${done >= 5 ? 'ok' : 'warn'}">${done}/5</span></h3>` +
      PERMS.map(([k, ic, t, d]) => {
        const on = k === 'assistant' ? false : !!perm[k];
        return `<div class="perm-row"><span class="ic" aria-hidden="true">${ic}</span>
          <span class="pt"><b>${t}</b><small>${d}</small></span>
          ${on ? '<span class="tag ok">AKTIF ✓</span>' : `<button class="btn ghost sm" data-perm="${k}" aria-label="Izinkan ${t}">Izinkan</button>`}</div>`;
      }).join('');
    $$('[data-perm]', $('#onbList')).forEach((b) => b.addEventListener('click', () => {
      const it = PERMS.find((x) => x[0] === b.dataset.perm); wizQueue = []; wizWait = false; wizTried = true; it[4]();
    }));
    const locked = (perm.sdk || 0) >= 33 && (!perm.accessibility || !perm.notifications);
    $('#onbRestricted').style.display = locked && wizTried ? '' : 'none';
    $('#onbNext').textContent = S().onboarded ? 'Selesai ✓' : (loggedIn() || !S().fb_configured ? 'Mulai pakai NONA ›' : 'Lanjut ke login ›');
  }
  let wizQueue = [], wizWait = false, wizTried = false;
  function wizNext() {
    readPerms();
    while (wizQueue.length && perm[wizQueue[0]]) wizQueue.shift();
    const k = wizQueue.shift();
    renderOnb();
    if (!k) { wizWait = false; toast(PERMS.filter(([x]) => x !== 'assistant').every(([x]) => perm[x]) ? 'Semua izin aktif ✓' : 'Selesai — izin yang belum aktif bisa diulang', 3500); return; }
    const it = PERMS.find((x) => x[0] === k);
    if (k === 'accessibility' || k === 'notifications') wizTried = true;
    toast(`Aktifkan: ${it[2]}`, 3500);
    wizWait = true;
    setTimeout(() => it[4](), 400);
  }
  window.NEXA_STATUS = () => {
    if (U.page === 'onboard') {
      if (wizWait) { wizWait = false; setTimeout(wizNext, 800); } else renderOnb();
    }
    if (U.page === 'settings' && $('#permList') && $('#permList').offsetParent) renderPerms();
  };
  $('#onbAll').addEventListener('click', () => {
    readPerms();
    wizQueue = PERMS.map((x) => x[0]).filter((k) => k !== 'assistant' && !perm[k]);
    if (!wizQueue.length) { toast('Semua izin sudah aktif ✓'); return; }
    wizNext();
  });
  $('#onbNext').addEventListener('click', () => {
    wizQueue = []; wizWait = false;
    const first = !S().onboarded;
    save({ onboarded: true });
    if (first && needLogin()) go('login'); else go(first ? 'home' : 'settings');
  });

  // ------------------------------------------------------------------ login
  function renderLogin() {
    const conf = !!S().fb_configured;
    $('#loginChoice').style.display = conf ? '' : 'none';
    $('#loginEmailBox').style.display = 'none';
    $('#loginNoFb').style.display = conf ? 'none' : '';
  }
  async function onLogin(r) {
    if (!r.ok) return toast(errText(r), 5000);
    storeLogin(r.data.session, r.data.profile);
    U.loadSettings();
    if (r.data.warning) toast('Masuk ✓ (profil belum tersimpan di server: ' + r.data.warning + ')', 5000);
    else toast(`Halo, ${r.data.profile.name || 'teman'}! 👋`);
    $('#loginPass').value = '';
    renderHeader();
    go('home');
    if (!S().gemini_key) setTimeout(() => toast('Langkah terakhir: isi Gemini API key kamu (Pengaturan → 🔑)', 5000), 1500);
    else greet(true);
  }
  $('#loginGoogle').addEventListener('click', async () => {
    const b = $('#loginGoogle'); b.disabled = true; b.innerHTML = '<span class="spinner"></span> Membuka akun Google…';
    const r = await fb('google');
    b.disabled = false; b.innerHTML = '<b class="g" aria-hidden="true">G</b> Masuk dengan Google';
    onLogin(r);
  });
  $('#loginEmailBtn').addEventListener('click', () => { $('#loginChoice').style.display = 'none'; $('#loginEmailBox').style.display = ''; $('#loginId').focus(); });
  $('#loginBack').addEventListener('click', renderLogin);
  let loginMode = 'login';
  $$('#loginSeg button').forEach((b) => b.addEventListener('click', () => {
    loginMode = b.dataset.mode;
    $$('#loginSeg button').forEach((x) => x.classList.toggle('on', x === b));
    $('#regNameBox').style.display = loginMode === 'register' ? '' : 'none';
    $('#loginGo').textContent = loginMode === 'register' ? 'Daftar' : 'Masuk';
    $('#loginPass').autocomplete = loginMode === 'register' ? 'new-password' : 'current-password';
  }));
  $('#loginGo').addEventListener('click', async () => {
    const body = { email: $('#loginId').value.trim(), password: $('#loginPass').value, name: $('#loginName').value.trim() };
    if (!body.email || !body.password) return toast('Isi email dan kata sandi');
    const btn = $('#loginGo'); btn.disabled = true;
    const r = await fb(loginMode === 'register' ? 'register' : 'login', body);
    btn.disabled = false;
    onLogin(r);
  });
  $('#loginReset').addEventListener('click', async () => {
    const email = $('#loginId').value.trim();
    if (!email) return toast('Tulis email akunmu dulu di kolom Email');
    const r = await fb('reset', { email });
    toast(r.ok ? `Tautan ganti kata sandi dikirim ke ${email} 📧 (cek juga folder Spam)` : errText(r), 5000);
  });
  $('#loginSkip').addEventListener('click', () => { skipLogin = true; go('home'); });

  /** Nona aktif otomatis & menyapa nama pengguna. */
  function greet(justLoggedIn) {
    const acc = account();
    if (!acc || S().auto_greet === false || !premiumOK() || !S().gemini_key) return;
    const name = acc.name || 'teman';
    A.liveStart(`[INFO SISTEM] Pengguna bernama ${name} ${justLoggedIn ? 'baru saja login' : 'baru membuka aplikasi'}. ` +
      `Sapa dia dengan menyebut namanya, hangat dan santai, lalu bilang singkat kamu siap bantu apa aja.`);
  }

  // ------------------------------------------------------------------ header & akun
  function renderHeader() {
    const acc = loggedIn() ? account() : null;
    $('#acctAvatar').innerHTML = avatarHtml(acc);
    $('#acctBtn').classList.toggle('has-pic', !!(acc && acc.photo));
    $$('.owner-only').forEach((el) => (el.style.display = isOwner() ? '' : 'none'));
    $$('.premium-ui').forEach((el) => (el.style.display = premiumOn() ? '' : 'none'));
    const sub = $('#setAcctSub'); if (sub) sub.textContent = acc ? (acc.name || '') + ' · ' + (acc.login || '') : 'Belum login — ketuk untuk masuk';
  }
  function renderAccount() {
    const acc = loggedIn() ? account() : null;
    $('#acctPic').innerHTML = avatarHtml(acc);
    $('#acctName').textContent = acc ? (acc.name || 'Tanpa nama') : 'Belum login';
    $('#acctUser').textContent = acc ? (acc.username ? '@' + acc.username + ' · ' : '') + (acc.login || '') : 'Masuk dengan Google atau email';
    $('#acctBio').textContent = acc ? acc.bio || '' : '';
    const [t, cls, until] = tierLabel();
    const tag = $('#acctTier'); tag.textContent = t; tag.className = 'tag ' + (cls || '');
    $('#acctPremSub').textContent = until ? `Aktif ${until}` : `${PRICE} / bulan`;
    $('#acctLoginBtn').style.display = acc ? 'none' : '';
    $$('#page-account .need-login').forEach((el) => (el.style.display = acc ? '' : 'none'));
    renderHeader();
  }
  $('#acctHead').addEventListener('click', () => (loggedIn() ? go('profile') : go('login')));

  // ------------------------------------------------------------------ edit profil
  let newPhoto = null;
  function renderProfile() {
    const acc = account(); if (!acc) return go('login');
    newPhoto = null;
    $('#profPic').innerHTML = avatarHtml(acc);
    $('#profName').value = acc.name || '';
    $('#profUser').value = acc.username || '';
    $('#profBio').value = acc.bio || '';
  }
  $('#profPhoto').addEventListener('change', (e) => {
    const f = e.target.files && e.target.files[0]; if (!f) return;
    const img = new Image();
    const rd = new FileReader();
    rd.onload = () => { img.src = rd.result; };
    img.onload = () => {
      const size = 256, c = document.createElement('canvas');
      c.width = c.height = size;
      const s = Math.min(img.width, img.height);
      c.getContext('2d').drawImage(img, (img.width - s) / 2, (img.height - s) / 2, s, s, 0, 0, size, size);
      newPhoto = c.toDataURL('image/jpeg', 0.8);
      $('#profPic').innerHTML = `<img src="${newPhoto}" alt="Foto profil baru">`;
    };
    rd.readAsDataURL(f);
  });
  $('#profSave').addEventListener('click', async () => {
    const body = { name: $('#profName').value.trim(), username: $('#profUser').value.trim(), bio: $('#profBio').value.trim() };
    if (newPhoto) body.photo = newPhoto;
    const btn = $('#profSave'); btn.disabled = true;
    const r = await fb('save_profile', body);
    btn.disabled = false;
    if (!r.ok) return toast(errText(r), 4500);
    storeProfile(r.data.profile);
    toast('Profil disimpan ✓');
    renderAccount(); go('account');
  });

  // ------------------------------------------------------------------ premium (sementara nonaktif, setelan tetap)
  function renderPremium() {
    const dev = (A.deviceId && A.deviceId()) || '—';
    $('#devId').textContent = dev;
    const [t, cls, until] = tierLabel();
    const tag = $('#premTag'); tag.textContent = t; tag.className = 'tag ' + (cls || '');
    if (!premiumOn()) $('#premStatus').innerHTML = '🎉 Saat ini <b>semua fitur gratis</b>. Langganan Premium dibuka lagi saat aplikasi resmi dirilis.';
    else if (!loggedIn()) $('#premStatus').innerHTML = '⚠️ Login dulu untuk berlangganan Premium.';
    else if (until) $('#premStatus').innerHTML = `✅ Premium aktif <b>${esc(until)}</b>. Semua fitur asisten AI terbuka.`;
    $('#premCode').value = '';
  }
  function copy(text, label) {
    const done = () => toast((label || 'Teks') + ' disalin ✓');
    if (A.copyText) { A.copyText(text); return done(); }
    if (navigator.clipboard) navigator.clipboard.writeText(text).then(done, () => toast(text, 5000)); else toast(text, 5000);
  }
  $$('[data-copy]').forEach((b) => b.addEventListener('click', () => copy(b.dataset.copy, 'Nomor rekening')));
  $('#devCopy').addEventListener('click', () => copy($('#devId').textContent, 'ID perangkat'));
  $('#premWa').addEventListener('click', () => {
    if (!loggedIn()) { toast('Login dulu ya'); return go('login'); }
    const acc = account();
    const msg = `Halo Baginda Natan, saya mau berlangganan NONA Premium (${PRICE}/bulan).\n` +
      `Sudah transfer ke ${BANK}.\nAkun: ${acc.name} (${acc.login})\nID perangkat: ${$('#devId').textContent}\n(bukti transfer terlampir)`;
    A.openUrl(`https://wa.me/${WA}?text=${encodeURIComponent(msg)}`);
  });
  $('#premGo').addEventListener('click', () => {
    if (!loggedIn()) { toast('Login dulu ya — Premium hanya untuk pengguna yang sudah login'); return go('login'); }
    const code = $('#premCode').value.trim().toUpperCase();
    if (!/^NX-[OPG]\d+-[0-9A-F]{16}$/.test(code)) return toast('Format kode salah. Contoh: NX-P20000-ABCDEF0123456789', 4000);
    let info = {}; try { info = JSON.parse(A.premiumCheck(code)); } catch (e) { info = { invalid: true }; }
    if (info.invalid) return toast('Kode aktivasi salah atau bukan untuk HP ini.', 4500);
    if (info.expired) return toast('Kode ini sudah kedaluwarsa.', 4500);
    save({ premium_code: code });
    toast(code.startsWith('NX-O') ? 'Selamat datang, Baginda Natan 👑' : 'Premium aktif! 🎉', 4000);
    renderPremium(); renderAccount();
  });

  // ------------------------------------------------------------------ saran & masukan (Firestore)
  const fmt = (ts) => new Date(Number(ts) || Date.now()).toLocaleString('id-ID', { dateStyle: 'medium', timeStyle: 'short' });
  function fbHtml(f, owner) {
    const reps = (f.replies || []).map((x) => `<div class="reply"><b>Balasan pembuat</b> · <small>${fmt(x.ts)}</small><br>${esc(x.text)}</div>`).join('');
    return `<div class="fb">
      ${owner ? `<div class="hint" style="margin:0"><b>${esc(f.name || 'Pengguna')}</b> · ${esc(f.email || '')}</div>` : ''}
      <div>${esc(f.text)}</div><small class="hint" style="margin:0">${fmt(f.ts)}</small>${reps}
      ${owner ? `<textarea class="rep" placeholder="Tulis balasan…" aria-label="Balasan"></textarea><button class="btn sm mt" data-reply="${esc(f.id)}">Balas</button>` : ''}</div>`;
  }
  async function loadMine() {
    $('#fbMine').innerHTML = '<div class="empty">Memuat…</div>';
    const r = await fb('fb_mine');
    $('#fbMine').innerHTML = r.ok && (r.data.items || []).length ? r.data.items.map((f) => fbHtml(f, false)).join('') : `<div class="empty">${r.ok ? 'Belum ada saran' : esc(errText(r))}</div>`;
  }
  $('#fbSend').addEventListener('click', async () => {
    if (!loggedIn()) { toast('Login dulu untuk mengirim saran'); return go('login'); }
    const text = $('#fbText').value.trim();
    if (text.length < 3) return toast('Tulis saran atau masukan dulu');
    const btn = $('#fbSend'); btn.disabled = true;
    const r = await fb('fb_send', { text });
    btn.disabled = false;
    if (!r.ok) return toast(errText(r), 4500);
    $('#fbText').value = '';
    toast('Terima kasih! Saranmu terkirim ke pembuat aplikasi 💌', 4000);
    loadMine();
  });
  $('#fbRefresh').addEventListener('click', loadMine);

  async function loadInbox() {
    $('#inboxList').innerHTML = '<div class="empty">Memuat…</div>';
    const r = await fb('fb_all');
    if (!r.ok) { $('#inboxList').innerHTML = `<div class="empty">${esc(errText(r))}</div>`; return; }
    const items = r.data.items || [];
    setBadge(items);
    $('#inboxList').innerHTML = items.length ? items.map((f) => `<div class="card">${fbHtml(f, true)}</div>`).join('') : '<div class="empty">Belum ada saran masuk</div>';
    $$('[data-reply]').forEach((btn) => btn.addEventListener('click', async () => {
      const box = btn.closest('.fb'); const text = box.querySelector('.rep').value.trim();
      if (!text) return toast('Tulis balasan dulu');
      btn.disabled = true;
      const rr = await fb('fb_reply', { id: btn.dataset.reply, text });
      btn.disabled = false;
      if (!rr.ok) return toast(errText(rr), 4000);
      toast('Balasan terkirim ✓'); loadInbox();
    }));
  }
  function setBadge(items) {
    const n = items.filter((f) => !(f.replies || []).length).length;
    const b = $('#notifBadge'); b.textContent = n; b.style.display = n ? '' : 'none';
  }
  $('#inboxRefresh').addEventListener('click', loadInbox);

  // ------------------------------------------------------------------ keluar
  $('#logoutBtn').addEventListener('click', async () => {
    await fb('logout');
    save({ session: '', account: '', user_name: '' });
    U.loadSettings();
    toast('Kamu sudah keluar dari akun');
    renderAccount();
    go(S().fb_configured ? 'login' : 'account');
  });

  // ------------------------------------------------------------------ pengaturan berkategori
  const CAT_TITLE = { umum: 'Umum', suara: 'Pengaturan suara', bahasa: 'Bahasa', terbatas: 'Izin setelan terbatas',
    izin: 'Izin & sistem', pustaka: 'Pustaka pribadi', panggil: 'Panggilan suara', kunci: 'Kunci API Gemini', tentang: 'Tentang NONA & Tutorial' };
  let curCat = null;
  // Tombol kembali: kategori pengaturan yang terbuka ditutup dulu (kembali ke daftar menu pengaturan)
  window.NEXA_BACK_EXT = (p) => {
    if (p === 'settings' && curCat) { const c = curCat; showCat(null); const b = $(`#setMenu [data-cat="${c}"]`); if (b) b.focus(); return true; }
    return false;
  };
  function showCat(cat) {
    curCat = cat || null;
    $('#setMenu').style.display = cat ? 'none' : '';
    $('#setBack').style.display = cat ? '' : 'none';
    $('#setTitle').textContent = cat ? CAT_TITLE[cat] || 'Pengaturan' : 'Pengaturan';
    $$('#page-settings [data-scat]').forEach((el) => {
      const show = el.dataset.scat === cat && !el.classList.contains('manual-voice');
      el.style.display = show ? '' : 'none';
    });
    $('#saveSettings').style.display = cat && !['terbatas', 'tentang', 'kunci', 'izin', 'pustaka', 'panggil'].includes(cat) ? '' : 'none';
    if (cat === 'izin') renderPerms();
    if (cat === 'pustaka' && window.NEXA_LIB) window.NEXA_LIB();
    if (cat === 'panggil' && window.NEXA_WAKE) window.NEXA_WAKE();
    if (cat === 'umum' && window.NEXA_SCRIPT_APPS) window.NEXA_SCRIPT_APPS();
    if (cat === 'kunci') $('#keysResult').innerHTML = '';
    $('#main').scrollTop = 0;
  }
  $$('[data-cat]').forEach((b) => b.addEventListener('click', () => { if (U.page !== 'settings') go('settings'); showCat(b.dataset.cat); }));
  $('#setBack').addEventListener('click', () => showCat(null));
  function renderPerms() {
    readPerms();
    const rows = [['runtime', 'Mikrofon, telepon, notifikasi, Bluetooth'], ['overlay', 'Tampil di atas aplikasi lain'], ['accessibility', 'Aksesibilitas'],
      ['notifications', 'Akses notifikasi'], ['battery', 'Bebas hemat baterai']];
    $('#permList').innerHTML = rows.map(([k, t]) => `<div class="hint" style="margin:3px 0">${perm[k] ? '✅' : '⚪'} ${t}</div>`).join('');
  }
  $('#permWizard').addEventListener('click', () => go('onboard'));
  $('#askAbout').addEventListener('click', () => {
    if (!S().gemini_key) { toast('Isi Gemini API key dulu ya'); return showCat('kunci'); }
    A.liveStart('[INFO SISTEM] Pengguna minta kamu menjelaskan seluruh fungsi, keunggulan, dan manfaat aplikasi NONA, ' +
      'termasuk siapa penciptanya. Jelaskan santai, runtut, dan tidak terlalu panjang.');
  });

  // ------------------------------------------------------------------ kunci fitur Premium (hanya bila Premium aktif)
  const GATED = '#orb, [data-go="live"], #chatSend, #dictate, .chip[data-say], #ttConnect, #wakeToggle, #gVoiceTest, #askAbout';
  document.addEventListener('click', (e) => {
    const el = e.target.closest(GATED);
    if (!el || premiumOK()) return;
    e.preventDefault(); e.stopImmediatePropagation();
    toast(loggedIn() ? 'Fitur ini khusus Premium 👑 — aktifkan dulu ya' : 'Login dulu, lalu aktifkan Premium 👑', 3500);
    go(loggedIn() ? 'premium' : 'login');
  }, true);
  document.addEventListener('change', (e) => {
    if (e.target.id === 'wakeToggle' && !premiumOK()) { e.target.checked = false; e.stopImmediatePropagation(); }
  }, true);

  // ------------------------------------------------------------------ navigasi halaman
  window.NEXA_ONGO = (p) => {
    document.body.classList.toggle('gated', GATE_PAGES.includes(p));
    if (p === 'onboard') { wizTried = false; renderOnb(); }
    if (p === 'login') renderLogin();
    if (p === 'account') renderAccount();
    if (p === 'profile') renderProfile();
    if (p === 'premium') renderPremium();
    if (p === 'feedback') { if (!loggedIn()) { toast('Login dulu ya'); return go('login'); } loadMine(); }
    if (p === 'inbox') { if (!isOwner()) { toast('Khusus pembuat aplikasi'); return go('account'); } loadInbox(); }
    if (p === 'settings') { showCat(null); renderHeader(); }
    $('#acctBtn').classList.toggle('on', ['account', 'profile', 'premium', 'feedback'].includes(p));
  };

  // ------------------------------------------------------------------ mulai
  renderHeader();
  if (!S().onboarded) go('onboard');
  else if (needLogin()) go('login');
  if (loggedIn() && S().fb_configured) {
    // segarkan profil & status pembuat di latar
    fb('me').then((r) => {
      if (r.ok) { storeProfile(r.data.profile); U.loadSettings(); renderHeader(); if (isOwner()) fb('fb_all').then((x) => x.ok && setBadge(x.data.items || [])); }
      else if (r.status === 401) { save({ session: '', account: '' }); renderHeader(); go('login'); }
    });
    try { if (!sessionStorage.getItem('nexaGreeted')) { sessionStorage.setItem('nexaGreeted', '1'); setTimeout(() => greet(false), 1200); } } catch (e) { /* abaikan */ }
  }
})();
