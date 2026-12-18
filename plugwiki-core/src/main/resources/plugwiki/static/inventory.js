// インベントリ（```inventory）: マスの名前を出す・説明とマスを結び付ける。編集画面のプレビューでも動くよう、document で受ける
(function () {
  var tip = null;
  function tipEl() {
    if (!tip) { tip = document.createElement('div'); tip.id = 'inv-tip'; document.body.appendChild(tip); }
    return tip;
  }
  function slotsOf(li) {
    var inv = document.getElementById(li.dataset.inv);
    return inv ? inv.querySelectorAll('.inv-slot[data-n="' + li.dataset.n + '"], .inv-name[data-n="' + li.dataset.n + '"]') : [];
  }
  document.addEventListener('mousemove', function (e) {
    var s = e.target.closest && e.target.closest('.inv-slot[data-name]');
    var t = tipEl();
    if (!s || e.target.closest('.inv-badge')) { t.style.display = 'none'; return; }
    t.textContent = s.dataset.name;
    if (s.dataset.goName) {
      var g = document.createElement('span');
      g.className = 'go';
      g.textContent = '➜ ' + s.dataset.goName;
      t.appendChild(g);
    }
    t.style.display = 'block';
    t.style.left = (e.clientX + 14) + 'px';
    t.style.top = (e.clientY - 28) + 'px';
  });
  document.addEventListener('mouseover', function (e) {
    var li = e.target.closest && e.target.closest('.inv-desc > li');
    if (li) slotsOf(li).forEach(function (s) { s.classList.add('hl'); });
  });
  document.addEventListener('mouseout', function (e) {
    var li = e.target.closest && e.target.closest('.inv-desc > li');
    if (li && !li.contains(e.relatedTarget)) slotsOf(li).forEach(function (s) { s.classList.remove('hl'); });
  });
  // 開く画面へ移る（同じページの GUI なら、そこまで動かして光らせる）
  function go(href) {
    if (href.charAt(0) !== '#') { location.href = href; return; }
    var inv = document.getElementById(href.slice(1));
    if (!inv) return;
    for (var d = inv.closest('details'); d; d = d.parentElement && d.parentElement.closest('details')) d.open = true;
    inv.scrollIntoView({ behavior: 'smooth', block: 'center' });
    inv.classList.add('flash');
    setTimeout(function () { inv.classList.remove('flash'); }, 1200);
  }
  document.addEventListener('click', function (e) {
    if (!e.target.closest) return;
    var g = e.target.closest('.inv-go') || (!e.target.closest('.inv-badge') && e.target.closest('.inv-slot[data-go]'));
    if (g) {
      e.preventDefault();
      go(g.getAttribute('href') || g.dataset.go);
      return;
    }
    var b = e.target.closest('.inv-badge');
    if (!b) return;
    var li = document.getElementById(b.getAttribute('href').slice(1));
    if (!li) return;
    e.preventDefault();
    li.scrollIntoView({ behavior: 'smooth', block: 'center' });
    li.classList.add('flash');
    setTimeout(function () { li.classList.remove('flash'); }, 1200);
  });
})();
