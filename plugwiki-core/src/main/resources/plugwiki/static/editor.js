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
      body: new URLSearchParams({ text: ta.value, path: pv.getAttribute("data-path") || "" })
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

  // ---- 見出しと表を入れる ----
  // カーソルのある行（選んでいれば、その中の空でない行すべて）を見出しにする。同じ大きさの見出しなら普通の行に戻す
  function heading(level) {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd;
    var ls = v.lastIndexOf("\n", s - 1) + 1;
    var le = v.indexOf("\n", e > s && v[e - 1] === "\n" ? e - 1 : e);
    if (le < 0) le = v.length;
    var marks = new Array(level + 1).join("#");
    var lines = v.slice(ls, le).split("\n");
    if (lines.length === 1 && lines[0].trim() === "") {
      replaceRange(ls, le, marks + " 見出し");
      ta.setSelectionRange(ls + level + 1, ls + level + 4);
      return;
    }
    var same = lines.every(function (l) { return l.trim() === "" || new RegExp("^#{" + level + "}\\s").test(l); });
    var out = lines.map(function (l) {
      if (l.trim() === "") return l;
      var body = l.replace(/^#{1,6}\s+/, "");
      return same ? body : marks + " " + body;
    }).join("\n");
    replaceRange(ls, le, out);
    ta.setSelectionRange(ls + out.length, ls + out.length);
  }

  // 表のひな形を入れる。表計算ソフトからコピーした範囲（タブ区切り）を選んでいれば、それを表にする
  function table() {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd;
    var sel = v.slice(s, e).replace(/\n+$/, "");
    var rows;
    if (sel.indexOf("\t") >= 0) {
      rows = sel.split("\n").map(function (l) { return l.split("\t").map(function (c) { return c.trim().replace(/\|/g, "\\|"); }); });
    } else {
      rows = [["見出し1", "見出し2", "見出し3"], ["内容", "内容", "内容"], ["内容", "内容", "内容"]];
    }
    var cols = Math.max.apply(null, rows.map(function (r) { return r.length; }));
    function line(r) {
      var c = [];
      for (var i = 0; i < cols; i++) c.push(r[i] === undefined || r[i] === "" ? " " : r[i]);
      return "| " + c.join(" | ") + " |";
    }
    var sep = "|" + new Array(cols + 1).join(":--|");
    var text = [line(rows[0]), sep].concat(rows.slice(1).map(line)).join("\n");
    // 表の前後は空行にする（前の段落につながると表にならない）
    var before = v.slice(0, s), after = v.slice(e);
    var pre = before === "" || /\n\n$/.test(before) ? "" : (/\n$/.test(before) ? "\n" : "\n\n");
    var post = after === "" || /^\n\n/.test(after) ? "" : (/^\n/.test(after) ? "\n" : "\n\n");
    replaceRange(s, e, pre + text + post);
    if (sel.indexOf("\t") < 0) {
      var first = s + pre.length + 2;
      ta.setSelectionRange(first, first + 4);
    }
  }

  // ---- 色（&color(色){文字}、表のマスは BGCOLOR(色): / COLOR(色):） ----
  var TEXT_COLORS = [["赤", "red"], ["青", "blue"], ["緑", "green"], ["オレンジ", "darkorange"], ["紫", "purple"], ["灰", "gray"]];
  var BG_COLORS = [["赤", "#ffe0e0"], ["黄", "#fff3c4"], ["緑", "#e0f2e0"], ["青", "#dde8ff"], ["紫", "#efe0ff"], ["灰", "#eeeeee"]];
  var COLOR_SPAN = /&color\([^(){}]*\)\{([^{}]*)\}/g;

  // 選んだ文字に色を付ける。color が null なら、カーソルのある &color(..){..} を外す
  function textColor(color) {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd;
    // カーソル（選んだ範囲）を含む &color(..){..} があれば、それを置き換える
    var ls = v.lastIndexOf("\n", s - 1) + 1, le = v.indexOf("\n", s); if (le < 0) le = v.length;
    var line = v.slice(ls, le), m, hit = null;
    COLOR_SPAN.lastIndex = 0;
    while ((m = COLOR_SPAN.exec(line))) {
      if (ls + m.index <= s && e <= ls + m.index + m[0].length) { hit = m; break; }
    }
    if (hit) {
      var a = ls + hit.index, inner = hit[1];
      var rep = color ? "&color(" + color + "){" + inner + "}" : inner;
      replaceRange(a, a + hit[0].length, rep);
      ta.setSelectionRange(a + rep.length - (color ? inner.length + 1 : inner.length), a + rep.length - (color ? 1 : 0));
      return;
    }
    if (!color) return;
    var sel = v.slice(s, e) || "文字";
    var head = "&color(" + color + "){";
    replaceRange(s, e, head + sel + "}");
    ta.setSelectionRange(s + head.length, s + head.length + sel.length);
  }

  // カーソルのある行が表の行なら、その行のマスの区切りを返す
  function tableRow() {
    var v = ta.value, s = ta.selectionStart;
    var ls = v.lastIndexOf("\n", s - 1) + 1, le = v.indexOf("\n", s); if (le < 0) le = v.length;
    var line = v.slice(ls, le);
    if (!/^\s*\|/.test(line) || /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/.test(line)) return null;
    var bars = [];
    for (var i = 0; i < line.length; i++) if (line[i] === "|" && line[i - 1] !== "\\") bars.push(i);
    if (bars.length < 2) return null;
    var cells = [];
    for (var k = 0; k + 1 < bars.length; k++) cells.push({ from: bars[k] + 1, to: bars[k + 1] });
    var col = -1;
    for (var c = 0; c < cells.length; c++) if (s - ls >= cells[c].from && s - ls <= cells[c].to) col = c;
    return { ls: ls, le: le, line: line, cells: cells, col: col };
  }

  // マスの先頭の BGCOLOR(..): / COLOR(..): を付け替える（color が null なら外す）
  function setCellColor(text, key, color) {
    var t = text.trim();
    var re = new RegExp("^(BGCOLOR|COLOR)\\([^()]*\\):", "i"), pre = [], m2;
    while ((m2 = re.exec(t))) { pre.push(m2[0]); t = t.slice(m2[0].length); }
    pre = pre.filter(function (p) { return p.toUpperCase().indexOf(key + "(") !== 0; });
    if (color) pre.unshift(key + "(" + color + "):");
    return " " + pre.join("") + t.trim() + " ";
  }

  function cellColor(key, color, wholeRow) {
    var row = tableRow(); if (!row) return;
    var line = row.line, out = "", last = 0;
    row.cells.forEach(function (c, i) {
      out += line.slice(last, c.from);
      var t = line.slice(c.from, c.to);
      out += wholeRow || i === row.col ? setCellColor(t, key, color) : t;
      last = c.to;
    });
    out += line.slice(last);
    replaceRange(row.ls, row.le, out);
    var pos = row.ls + out.length;
    ta.setSelectionRange(pos, pos);
  }

  // メニューの中身を色の一覧に入れ替える
  function palette(title, colors, pick, isBg) {
    menu.textContent = "";
    var h = document.createElement("div");
    h.className = "ctx-title";
    h.textContent = title;
    menu.appendChild(h);
    colors.forEach(function (c) {
      var b = document.createElement("button");
      b.type = "button";
      var sw = document.createElement("span");
      sw.className = "ctx-swatch";
      sw.style.background = c[1];
      b.appendChild(sw);
      var label = document.createElement("span");
      label.textContent = c[0];
      if (!isBg) label.style.color = c[1];
      b.appendChild(label);
      b.addEventListener("mousedown", function (e) { e.preventDefault(); });
      b.addEventListener("click", function () { hideMenu(); pick(c[1]); });
      menu.appendChild(b);
    });
    menu.appendChild(document.createElement("hr"));
    item("色を消す", function () { pick(null); });
  }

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

  // 押してもメニューを閉じず、中身を入れ替える項目
  function subItem(label, fn) {
    var b = document.createElement("button");
    b.type = "button";
    b.textContent = label;
    b.addEventListener("mousedown", function (e) { e.preventDefault(); });
    b.addEventListener("click", function (e) { e.stopPropagation(); fn(); });
    menu.appendChild(b);
  }

  ta.addEventListener("contextmenu", function (e) {
    if (e.shiftKey) return;
    e.preventDefault();
    var hasSel = ta.selectionStart !== ta.selectionEnd;
    menu.textContent = "";
    item("🖼 画像を貼る", openPicker);
    menu.appendChild(document.createElement("hr"));
    item("大見出し（##）", function () { heading(2); });
    item("中見出し（###）", function () { heading(3); });
    item("小見出し（####）", function () { heading(4); });
    item(ta.value.slice(ta.selectionStart, ta.selectionEnd).indexOf("\t") >= 0 ? "▦ 選んだ範囲を表にする" : "▦ 表", table);
    menu.appendChild(document.createElement("hr"));
    subItem("🎨 文字の色 ▸", function () { palette("文字の色", TEXT_COLORS, textColor, false); });
    if (tableRow()) {
      subItem("🎨 マスの背景色 ▸", function () { palette("マスの背景色", BG_COLORS, function (c) { cellColor("BGCOLOR", c, false); }, true); });
      subItem("🎨 行の背景色 ▸", function () { palette("行の背景色", BG_COLORS, function (c) { cellColor("BGCOLOR", c, true); }, true); });
      subItem("🎨 行の文字の色 ▸", function () { palette("行の文字の色", TEXT_COLORS, function (c) { cellColor("COLOR", c, true); }, false); });
    }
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
