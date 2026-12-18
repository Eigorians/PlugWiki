// PlugWiki の編集画面：プレビュー、右クリックメニュー、画像の一時置き場から貼る、プレビューの画像をドラッグして大きさを変える
(function () {
  "use strict";
  var ta = document.querySelector(".editor-text");
  var pv = document.getElementById("editor-preview");
  if (!ta || !pv) return;

  // ---- プレビュー ----
  var timer = null, seq = 0;
  function refresh() {
    var my = ++seq;
    fetch("/api/preview", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ text: ta.value })
    }).then(function (r) { return r.ok ? r.text() : Promise.reject(r.status); })
      .then(function (html) {
        if (my !== seq) return;
        pv.innerHTML = html;
        setupResize();
      }).catch(function () { });
  }
  ta.addEventListener("input", function () { clearTimeout(timer); timer = setTimeout(refresh, 400); });
  refresh();

  // ---- 本文の中の画像 ![説明](URL) を探す（コードの中は数えない） ----
  var IMAGE = /!\[([^\]\n]*)\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)/g;
  function images() {
    var masked = ta.value
      .replace(/^(```|~~~)[\s\S]*?^\1/gm, function (m) { return m.replace(/[^\n]/g, " "); })
      .replace(/`[^`\n]*`/g, function (m) { return m.replace(/./g, " "); });
    var list = [], m;
    IMAGE.lastIndex = 0;
    while ((m = IMAGE.exec(masked)) !== null) {
      if (m[2].indexOf("/mc/") === 0) continue; // 絵文字
      list.push({ start: m.index, alt: ta.value.substr(m.index + 2, m[1].length) });
    }
    return list;
  }

  // 本文を書き換える（Ctrl+Z で戻せるように、できれば入力として入れる）
  function replaceRange(start, end, text) {
    ta.focus();
    ta.setSelectionRange(start, end);
    var ok = false;
    try { ok = document.execCommand("insertText", false, text); } catch (e) { ok = false; }
    if (!ok) ta.setRangeText(text, start, end, "end");
    clearTimeout(timer);
    refresh();
  }

  function insertAt(pos, text) { replaceRange(pos, pos, text); }

  // ---- プレビューの画像をドラッグして大きさを変える ----
  var badge = document.createElement("div");
  badge.className = "resize-badge";
  document.body.appendChild(badge);

  function setupResize() {
    var imgs = pv.querySelectorAll("img[data-img]");
    Array.prototype.forEach.call(imgs, function (img) {
      img.title = "左右にドラッグして大きさを変える";
      img.addEventListener("pointerdown", function (ev) {
        if (ev.button !== 0) return;
        ev.preventDefault();
        var startX = ev.clientX, startW = img.getBoundingClientRect().width, w = Math.round(startW), moved = false;
        img.setPointerCapture(ev.pointerId);
        img.classList.add("resizing");
        function move(e) {
          var dx = e.clientX - startX;
          if (Math.abs(dx) > 2) moved = true;
          w = Math.max(16, Math.min(2000, Math.round(startW + dx)));
          img.style.width = w + "px";
          img.style.height = "auto";
          badge.textContent = w + " px";
          badge.style.left = (e.clientX + 12) + "px";
          badge.style.top = (e.clientY + 12) + "px";
          badge.style.display = "block";
        }
        function up() {
          img.removeEventListener("pointermove", move);
          img.removeEventListener("pointerup", up);
          img.removeEventListener("pointercancel", up);
          img.classList.remove("resizing");
          badge.style.display = "none";
          if (moved) setSize(parseInt(img.getAttribute("data-img"), 10), img.getAttribute("alt") || "", w);
        }
        img.addEventListener("pointermove", move);
        img.addEventListener("pointerup", up);
        img.addEventListener("pointercancel", up);
      });
    });
  }

  // n 番目の画像の説明を「説明|幅」にする
  function setSize(n, alt, width) {
    var list = images();
    var target = list[n];
    // 番号がずれていたら（参照形式の画像など）、説明が同じものを探す
    if (!target || target.alt.replace(/\s*\|[^|]*$/, "") !== alt) {
      target = list.filter(function (x) { return x.alt.replace(/\s*\|[^|]*$/, "") === alt; })[0];
    }
    if (!target) return;
    var base = target.alt.replace(/\s*\|[^|]*$/, "");
    replaceRange(target.start + 2, target.start + 2 + target.alt.length, base + "|" + width);
  }

  // ---- 画像を貼る（一時置き場から選ぶ） ----
  var dialog = document.getElementById("image-picker");
  var listBox = document.getElementById("image-picker-list");
  var caret = 0;
  var PLAYER_KEY = "plugwiki.player";

  function ago(iso) {
    var s = (Date.now() - new Date(iso).getTime()) / 1000;
    if (s < 60) return "たった今";
    if (s < 3600) return Math.floor(s / 60) + " 分前";
    return Math.floor(s / 3600) + " 時間前";
  }

  function openPicker() {
    caret = ta.selectionStart;
    listBox.textContent = "読み込み中…";
    if (dialog.showModal) dialog.showModal(); else dialog.setAttribute("open", "");
    fetch("/api/inbox").then(function (r) { return r.json(); }).then(function (items) {
      listBox.textContent = "";
      if (!items.length) {
        var p = document.createElement("p");
        p.className = "note";
        p.textContent = "一時置き場に画像がありません。マイクラで /plugwiki image <名前> <URL> を実行すると、ここに出ます。";
        listBox.appendChild(p);
        return;
      }
      // プレイヤーごとに分ける。前に選んだプレイヤーを一番上に、あとは新しく入れた順
      var groups = {}, order = [];
      items.forEach(function (it) {
        if (!groups[it.player]) { groups[it.player] = []; order.push(it.player); }
        groups[it.player].push(it);
      });
      var me = localStorage.getItem(PLAYER_KEY);
      if (me && groups[me]) order = [me].concat(order.filter(function (p) { return p !== me; }));
      order.forEach(function (player, i) {
        var d = document.createElement("details");
        d.className = "picker-group";
        if (i === 0 || order.length <= 2) d.open = true;
        var s = document.createElement("summary");
        s.textContent = player + "（" + groups[player].length + " 枚）";
        d.appendChild(s);
        var grid = document.createElement("div");
        grid.className = "picker-grid";
        groups[player].forEach(function (it) {
          var b = document.createElement("button");
          b.type = "button";
          b.className = "picker-item";
          var img = document.createElement("img");
          img.src = it.url;
          img.alt = it.name;
          img.loading = "lazy";
          var name = document.createElement("span");
          name.className = "picker-name";
          name.textContent = it.name;
          var time = document.createElement("span");
          time.className = "picker-time";
          time.textContent = ago(it.at);
          b.appendChild(img); b.appendChild(name); b.appendChild(time);
          b.addEventListener("click", function () {
            localStorage.setItem(PLAYER_KEY, player);
            closePicker();
            insertAt(caret, "![" + it.name + "](" + it.url + ")");
          });
          grid.appendChild(b);
        });
        d.appendChild(grid);
        listBox.appendChild(d);
      });
    }).catch(function () { listBox.textContent = "一覧を読めませんでした。"; });
  }

  function closePicker() { if (dialog.close) dialog.close(); else dialog.removeAttribute("open"); }

  document.getElementById("image-picker-close").addEventListener("click", closePicker);
  dialog.addEventListener("click", function (e) { if (e.target === dialog) closePicker(); });
  Array.prototype.forEach.call(document.querySelectorAll(".open-image-picker"), function (b) {
    b.addEventListener("click", openPicker);
  });

  // ---- 右クリックメニュー（Shift を押しながら右クリックで、いつものメニュー） ----
  var menu = document.createElement("div");
  menu.className = "ctx-menu";
  document.body.appendChild(menu);
  var canPaste = !!(navigator.clipboard && navigator.clipboard.readText && window.isSecureContext);

  function item(label, fn, enabled) {
    var b = document.createElement("button");
    b.type = "button";
    b.textContent = label;
    b.disabled = enabled === false;
    b.addEventListener("mousedown", function (e) { e.preventDefault(); });
    b.addEventListener("click", function () { hideMenu(); fn(); });
    menu.appendChild(b);
  }

  function hideMenu() { menu.style.display = "none"; }

  ta.addEventListener("contextmenu", function (e) {
    if (e.shiftKey) return;
    e.preventDefault();
    var hasSel = ta.selectionStart !== ta.selectionEnd;
    menu.textContent = "";
    item("🖼 画像を貼る", openPicker);
    var hr = document.createElement("hr");
    menu.appendChild(hr);
    item("切り取り", function () { ta.focus(); document.execCommand("cut"); }, hasSel);
    item("コピー", function () { ta.focus(); document.execCommand("copy"); }, hasSel);
    if (canPaste) {
      item("貼り付け", function () {
        var s = ta.selectionStart, en = ta.selectionEnd;
        navigator.clipboard.readText().then(function (t) { replaceRange(s, en, t); });
      });
    } else {
      item("貼り付けは Ctrl+V", function () { ta.focus(); }, false);
    }
    item("すべて選択", function () { ta.focus(); ta.select(); });
    menu.style.display = "block";
    var x = Math.min(e.clientX, window.innerWidth - menu.offsetWidth - 4);
    var y = Math.min(e.clientY, window.innerHeight - menu.offsetHeight - 4);
    menu.style.left = x + "px";
    menu.style.top = y + "px";
  });
  document.addEventListener("click", hideMenu);
  document.addEventListener("scroll", hideMenu, true);
  document.addEventListener("keydown", function (e) { if (e.key === "Escape") hideMenu(); });
})();
