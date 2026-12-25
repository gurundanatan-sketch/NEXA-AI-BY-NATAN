/* Panggilan suara: model "Halo Nona" (tanpa bip), rekaman panggilan pribadi, uji & kepekaan. */
(() => {
  const U = window.NEXA_UI;
  const { A, $, $$, esc, toast } = U;
  const S = () => U.S;

  function info() { try { return JSON.parse(A.wakeInfo ? A.wakeInfo() : '{}'); } catch (e) { return {}; } }

  function render() {
    const i = info();
    const models = i.models || [];
    const p = i.personal || {};
    const name = (S().assistant_name || 'Nona').toLowerCase();
    let opts = `<option value="auto">Otomatis — ikut nama asisten ("halo ${esc(name)}")</option>`;
    opts += models.map((m) => `<option value="${esc(m.slug)}">"${esc(m.phrase)}"${m.recall ? ` — kena ${Math.round(m.recall * 100)}%` : ''}</option>`).join('');
    opts += `<option value="personal">Rekaman pribadi${p.phrase ? ` "${esc(p.phrase)}"` : ''}${p.ready ? '' : ' (belum dibuat)'}</option>`;
    $('#wakeModel').innerHTML = opts;
    $$('[data-wake]').forEach((el) => { const v = S()[el.dataset.wake]; if (v !== undefined) el.value = String(v); });
    if (![...$('#wakeModel').options].some((o) => o.selected && o.value === String(S().wake_model))) $('#wakeModel').value = 'auto';
    $('#wakeActive').textContent = `Sedang dipakai: ${i.active || '-'}` + (i.engine ? '' : ' · Model "Halo Nona" belum ada — sedang/akan dilatih otomatis saat nexa-update.');
    if (!$('#wakePhrase').value) $('#wakePhrase').value = p.phrase || `halo ${name}`;
    $('#wakeCount').textContent = `Rekaman: ${p.samples || 0}` + (p.ready ? ` · panggilan pribadi "${p.phrase}" siap (${p.count})` : '');
  }

  $$('[data-wake]').forEach((el) => el.addEventListener('change', () => {
    const v = el.dataset.wake === 'wake_sens' ? Number(el.value) : el.value;
    U.save({ [el.dataset.wake]: v });
    A.restartWake && A.restartWake();
    toast('Disimpan ✓'); setTimeout(render, 300);
  }));

  const phrase = () => ($('#wakePhrase').value || '').trim().toLowerCase();
  const say = (t) => { $('#wakeStatus').textContent = t; };
  $('#wakeRec').addEventListener('click', () => { say('Bersiap… ucapkan panggilanmu setelah bunyi bip.'); A.wakeRecord && A.wakeRecord(); });
  $('#wakeBuild').addEventListener('click', () => {
    if (!phrase()) return toast('Isi kata panggilan dulu');
    say('Memproses rekaman…'); A.wakeBuild && A.wakeBuild(phrase());
  });
  $('#wakeExport').addEventListener('click', () => { if (!phrase()) return toast('Isi kata panggilan dulu'); A.wakeExport && A.wakeExport(phrase()); });
  $('#wakeClear').addEventListener('click', (e) => {
    const b = e.currentTarget;
    if (!b.dataset.sure) { b.dataset.sure = '1'; b.textContent = 'Yakin hapus? Ketuk lagi'; return; }
    delete b.dataset.sure; b.textContent = '🗑️ Hapus rekaman'; A.wakeClear && A.wakeClear();
  });
  $('#wakeTest').addEventListener('click', () => { say('Bersiap…'); A.wakeTest && A.wakeTest(); });

  const prev = window.NEXA_EXT;
  window.NEXA_EXT = (ev) => {
    if (ev.type === 'wake') {
      const d = ev.data || {};
      if (d.text) { say(d.text); toast(d.text); }
      if (d.refresh) render();
      return;
    }
    if (prev) prev(ev);
  };
  window.NEXA_WAKE = render;

  // Pilihan aplikasi Alkitab / Al-Qur'an / hadits (dari aplikasi yang terpasang di HP pengguna)
  function fillApps() {
    let a = {};
    try { a = JSON.parse(A.scriptureApps ? A.scriptureApps() : '{}'); } catch (e) {}
    $$('[data-apps]').forEach((sel) => {
      const list = a[sel.dataset.apps] || [];
      sel.innerHTML = '<option value="auto">Otomatis (sesuai aplikasi di HP)</option>' +
        list.map((x) => `<option value="${esc(x.pkg)}">${esc(x.label)}</option>`).join('');
      const v = S()[sel.dataset.pref] || 'auto';
      sel.value = [...sel.options].some((o) => o.value === v) ? v : 'auto';
    });
  }
  fillApps();
  window.NEXA_SCRIPT_APPS = fillApps;
  const up = document.getElementById('updateBtn');
  if (up) up.addEventListener('click', () => { if (A.checkUpdate) A.checkUpdate(); });
})();
