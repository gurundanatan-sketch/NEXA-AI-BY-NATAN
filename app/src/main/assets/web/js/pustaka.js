/* Pustaka pribadi — buku PDF/TXT milik pengguna (disimpan hanya di HP). */
(() => {
  const U = window.NEXA_UI;
  const { A, $, esc, toast } = U;

  function books() { try { return JSON.parse(A.libraryList ? A.libraryList() : '[]'); } catch (e) { return []; } }

  function render() {
    const list = books();
    const box = $('#libList');
    if (!list.length) { box.innerHTML = '<p class="hint">Belum ada buku.</p>'; return; }
    box.innerHTML = list.map((b) => `
      <div class="card" style="margin:8px 0;padding:10px" data-id="${esc(b.id)}">
        <b>${esc(b.title)}</b>
        <p class="hint">${esc(b.author || 'Penulis belum diisi')} · ${b.pages} halaman · ${Number(b.words || 0).toLocaleString('id-ID')} kata</p>
        <label class="hint">Judul<input type="text" class="lib-title" value="${esc(b.title)}" aria-label="Judul buku"></label>
        <label class="hint">Penulis<input type="text" class="lib-author" value="${esc(b.author || '')}" placeholder="mis. Christian Prince" aria-label="Nama penulis"></label>
        <div class="grid g2 mt"><button class="btn ghost sm lib-save">Simpan</button><button class="btn ghost sm lib-del">🗑️ Hapus</button></div>
      </div>`).join('');
    box.querySelectorAll('[data-id]').forEach((el) => {
      const id = el.dataset.id;
      el.querySelector('.lib-save').addEventListener('click', () => {
        A.libraryUpdate(id, el.querySelector('.lib-title').value, el.querySelector('.lib-author').value);
        toast('Data buku disimpan ✓'); render();
      });
      el.querySelector('.lib-del').addEventListener('click', () => {
        const btn = el.querySelector('.lib-del');
        if (!btn.dataset.sure) { btn.dataset.sure = '1'; btn.textContent = 'Yakin hapus? Ketuk lagi'; return; }
        A.libraryRemove(id); toast('Buku dihapus'); render();
      });
    });
  }

  $('#libAdd').addEventListener('click', () => {
    if (!A.libraryAdd) return toast('Fitur ini butuh versi aplikasi terbaru');
    A.libraryAdd();
  });

  const prev = window.NEXA_EXT;
  window.NEXA_EXT = (ev) => {
    if (ev.type === 'pustaka') {
      const d = ev.data || {};
      $('#libStatus').textContent = d.text || '';
      if (d.state === 'done' || d.state === 'error') { toast(d.text || ''); render(); }
      return;
    }
    if (prev) prev(ev);
  };
  window.NEXA_LIB = render;
})();
