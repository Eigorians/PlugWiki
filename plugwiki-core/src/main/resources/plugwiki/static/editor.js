// PlugWiki の編集画面：プレビュー、右クリックメニュー、画像の一時置き場から貼る、プレビューの画像をドラッグして大きさを変える
(function () {
  "use strict";
  var ta = document.querySelector(".editor-text");
  var pv = document.getElementById("editor-preview");
  if (!ta || !pv) return;
  // 編集欄を CodeMirror にする（見た目をプレビューに寄せる）。ta は textarea と同じように使える窓口になる。
  // 読み込めなかったときや ?plain=1 のときは、今までの textarea のまま
  if (window.PlugWikiCM && !/[?&]plain=1(&|$)/.test(location.search)) {
    try { ta = window.PlugWikiCM.create(ta, { path: pv.getAttribute("data-path") || "" }); } catch (e) { if (window.console) console.error(e); }
  }

  // ---- プレビューの開け閉め（CodeMirror の編集欄のときだけ。閉じているあいだはプレビューを作らない） ----
  var PREVIEW_KEY = "plugwiki.showPreview";
  var wrap = pv.parentElement;
  var previewBtn = document.querySelector(".toggle-preview");
  var previewOn = !ta.isCM || localStorage.getItem(PREVIEW_KEY) === "1";
  var previewStale = false;
  function applyPreview() {
    wrap.classList.toggle("no-preview", !previewOn);
    if (previewBtn) previewBtn.setAttribute("aria-pressed", previewOn ? "true" : "false");
    var fb = document.querySelector(".follow-caret");
    if (fb) fb.hidden = !previewOn;
  }
  if (ta.isCM && previewBtn) {
    previewBtn.hidden = false;
    previewBtn.addEventListener("click", function () {
      previewOn = !previewOn;
      localStorage.setItem(PREVIEW_KEY, previewOn ? "1" : "0");
      applyPreview();
      if (previewOn && previewStale) refresh();
      else if (previewOn) follow(false);
    });
  }
  applyPreview();

  // ---- プレビュー ----
  var timer = null, seq = 0;
  function refresh() {
    if (!previewOn) { previewStale = true; return; }
    previewStale = false;
    var my = ++seq;
    fetch("/api/preview", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ text: ta.value, path: pv.getAttribute("data-path") || "" })
    }).then(function (r) { return r.ok ? r.text() : Promise.reject(r.status); })
      .then(function (html) {
        if (my !== seq) return;
        var keep = pv.scrollTop;
        pv.innerHTML = html;
        pv.scrollTop = keep;
        setupResize();
        follow(false);
      }).catch(function () { });
  }
  ta.addEventListener("input", function () { clearTimeout(timer); timer = setTimeout(refresh, 400); });
  refresh();

  // ---- カーソルのある所を、プレビューで追いかけて色を付ける ----
  // プレビューのかたまりには、元の本文の行（0 から）が data-line で付いている
  var FOLLOW_KEY = "plugwiki.followCaret";
  var followOn = localStorage.getItem(FOLLOW_KEY) !== "0";
  var followBtn = document.querySelector(".follow-caret");
  var userScrollUntil = 0, lastLine = -1, frame = 0;

  function caretLine() {
    var v = ta.value, end = ta.selectionStart, n = 0;
    for (var i = v.indexOf("\n"); i !== -1 && i < end; i = v.indexOf("\n", i + 1)) n++;
    return n;
  }

  // 行がその行以前で一番近いかたまり。同じ行なら、後に出てくる（内側の）もの。部品の中身は部品の枠ごと
  function blockFor(line) {
    var best = null, bestLine = -1;
    var els = pv.querySelectorAll("[data-line]");
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var l = parseInt(el.getAttribute("data-line"), 10);
      if (l > line || l < bestLine) continue;
      var part = el.parentElement && el.parentElement.closest("[data-part]");
      if (part && pv.contains(part)) continue;
      best = el; bestLine = l;
    }
    // 閉じた折りたたみの中なら、折りたたみの見出しに
    if (best) {
      var d = best.parentElement && best.parentElement.closest("details:not([open])");
      while (d && pv.contains(d)) { best = d; d = d.parentElement && d.parentElement.closest("details:not([open])"); }
    }
    return best;
  }

  // カーソルのあるかたまりの左横を照らす印（プレビューを描き直すと消えるので、無ければ作り直す）
  function placeMark() {
    var el = followOn ? pv.querySelector(".pv-cursor") : null;
    var mark = pv.querySelector(".pv-caret");
    if (!el) { if (mark) mark.remove(); return; }
    if (!mark) {
      mark = document.createElement("div");
      mark.className = "pv-caret";
      mark.setAttribute("aria-hidden", "true");
      pv.appendChild(mark);
    }
    var pr = pv.getBoundingClientRect(), er = el.getBoundingClientRect();
    var top = er.top - pr.top - pv.clientTop + pv.scrollTop;
    var left = er.left - pr.left - pv.clientLeft + pv.scrollLeft;
    mark.style.top = top + "px";
    mark.style.height = Math.max(er.height, 16) + "px";
    mark.style.left = Math.max(2, left - 11) + "px";
  }

  function follow(fromCaret) {
    if (!previewOn) return;
    var old = pv.querySelector(".pv-cursor");
    if (!followOn) { if (old) old.classList.remove("pv-cursor"); placeMark(); return; }
    var line = caretLine();
    var el = blockFor(line);
    if (old && old !== el) old.classList.remove("pv-cursor");
    if (el) el.classList.add("pv-cursor");
    placeMark();
    if (!el) return;
    // 行が変わったとき、または描き直したときだけスクロール。プレビューを自分で動かした直後は追わない
    if ((fromCaret && line === lastLine) || Date.now() < userScrollUntil) return;
    lastLine = line;
    var pr = pv.getBoundingClientRect(), er = el.getBoundingClientRect();
    var margin = Math.min(60, pr.height / 4);
    if (er.top < pr.top + margin || er.bottom > pr.bottom - margin) {
      var target = pv.scrollTop + (er.top - pr.top) - Math.max(margin, (pr.height - Math.min(er.height, pr.height)) / 3);
      pv.scrollTo({ top: Math.max(0, target), behavior: fromCaret ? "smooth" : "auto" });
    }
  }

  function scheduleFollow() {
    if (frame) return;
    frame = setTimeout(function () { frame = 0; follow(true); }, 30);
  }

  if (ta.isCM) ta.addEventListener("caret", function () { if (ta.hasFocus()) scheduleFollow(); });
  else document.addEventListener("selectionchange", function () { if (document.activeElement === ta) scheduleFollow(); });
  ["keyup", "click", "focus"].forEach(function (t) { ta.addEventListener(t, scheduleFollow); });
  window.addEventListener("resize", placeMark);
  pv.addEventListener("load", placeMark, true); // 画像が読み込まれて、高さが変わったとき
  pv.addEventListener("toggle", placeMark, true); // 折りたたみを開け閉めしたとき
  ["wheel", "touchmove", "mousedown", "keydown"].forEach(function (t) {
    pv.addEventListener(t, function () { userScrollUntil = Date.now() + 3000; }, { passive: true });
  });

  function setFollow(on) {
    followOn = on;
    localStorage.setItem(FOLLOW_KEY, on ? "1" : "0");
    if (followBtn) followBtn.setAttribute("aria-pressed", on ? "true" : "false");
    lastLine = -1;
    userScrollUntil = 0;
    follow(false);
  }
  if (followBtn) {
    followBtn.setAttribute("aria-pressed", followOn ? "true" : "false");
    followBtn.addEventListener("click", function () { setFollow(!followOn); });
  }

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
    if (ta.isCM) {
      ta.replace(start, end, text);
      ta.focus();
      clearTimeout(timer);
      refresh();
      return;
    }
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

  // ---- 画像を貼る（右クリック →「🖼 画像を貼る」。パソコンのフォルダーから選ぶ） ----
  var fileInput = document.createElement("input");
  fileInput.type = "file";
  fileInput.accept = "image/*";
  fileInput.multiple = true;
  fileInput.hidden = true;
  document.body.appendChild(fileInput);
  function openPicker() { fileInput.value = ""; fileInput.click(); }
  fileInput.addEventListener("change", function () {
    var files = imageFiles(fileInput.files);
    if (files.length) { ta.focus(); uploadImages(files); }
  });

  // ---- 画像のコピー＆ペースト・ドラッグ（ゲーム内の /wiki edit のリンクで許可した人だけ） ----
  var canPasteImage = ta.getAttribute("data-paste") === "1";
  var maxBytes = parseInt(ta.getAttribute("data-max-bytes"), 10) || 5 * 1024 * 1024;
  var MAX_SIDE = 1920;          // これより大きい画像は縮める
  var SHRINK_OVER = 1024 * 1024; // これより重い画像も縮める

  function toast(msg, bad) {
    var t = document.createElement("div");
    t.className = "editor-toast" + (bad ? " bad" : "");
    t.textContent = msg;
    document.body.appendChild(t);
    setTimeout(function () { t.remove(); }, bad ? 6000 : 2500);
  }

  function canvasBlob(canvas, type, q) {
    return new Promise(function (ok) { canvas.toBlob(ok, type, q); });
  }

  // 大きい・重い画像を縮める（GIF は動きが止まるので縮めない）
  function shrink(file) {
    if (file.type === "image/gif" || !window.createImageBitmap) return Promise.resolve(file);
    return createImageBitmap(file).then(function (bmp) {
      var side = Math.max(bmp.width, bmp.height);
      if (side <= MAX_SIDE && file.size <= SHRINK_OVER) return file;
      var scale = Math.min(1, MAX_SIDE / side);
      function attempt(s) {
        var c = document.createElement("canvas");
        c.width = Math.max(1, Math.round(bmp.width * s));
        c.height = Math.max(1, Math.round(bmp.height * s));
        c.getContext("2d").drawImage(bmp, 0, 0, c.width, c.height);
        return canvasBlob(c, "image/webp", 0.9).then(function (b) {
          if (!b || b.type !== "image/webp") return canvasBlob(c, "image/png");
          return b;
        }).then(function (b) {
          if (b && b.size > maxBytes && s > 0.1) return attempt(s * 0.75);
          return b && b.size < file.size ? b : file;
        });
      }
      return attempt(scale);
    }).catch(function () { return file; });
  }

  function uploadImages(files) {
    if (!canPasteImage) {
      toast("画像を貼るには、マイクラで /wiki edit を実行して、出てきたリンクを開いてください", true);
      return;
    }
    var pos = ta.selectionEnd;
    files.reduce(function (p, file) {
      return p.then(function () {
        toast("画像を送っています…");
        return shrink(file).then(function (blob) {
          if (blob.size > maxBytes) throw new Error("画像が大きすぎます（上限 " + Math.round(maxBytes / 1024 / 1024) + " MB）");
          return fetch("/api/paste", { method: "POST", headers: { "Content-Type": blob.type || "image/png" }, body: blob });
        }).then(function (r) {
          if (!r.ok) return r.text().then(function (t) { throw new Error(t || ("送れませんでした（" + r.status + "）")); });
          return r.json();
        }).then(function (img) {
          var before = ta.value.slice(0, pos);
          var text = (before && !/\n$/.test(before) ? "\n" : "") + "![" + img.name + "](" + img.url + ")\n";
          insertAt(pos, text);
          pos += text.length;
        });
      });
    }, Promise.resolve()).catch(function (e) { toast(e.message || "画像を送れませんでした", true); });
  }

  function imageFiles(list) {
    return Array.prototype.filter.call(list || [], function (f) { return f.type && f.type.indexOf("image/") === 0; });
  }

  ta.addEventListener("paste", function (e) {
    var files = imageFiles(e.clipboardData && e.clipboardData.files);
    if (!files.length) return; // 文字の貼り付けはいつもどおり
    e.preventDefault();
    uploadImages(files);
  });
  ta.addEventListener("dragover", function (e) {
    if (e.dataTransfer && Array.prototype.indexOf.call(e.dataTransfer.types, "Files") >= 0) e.preventDefault();
  });
  ta.addEventListener("drop", function (e) {
    var files = imageFiles(e.dataTransfer && e.dataTransfer.files);
    if (!files.length) return;
    e.preventDefault();
    ta.focus();
    uploadImages(files);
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

  // ---- 目次・ページ一覧・折りたたみ・部品を入れる ----
  // カーソルの行が空ならそこに、空でなければその行の下に、前後を空行で区切って入れる
  function insertBlock(text, selFrom, selLen) {
    var v = ta.value, s = ta.selectionStart;
    var ls = v.lastIndexOf("\n", s - 1) + 1, le = v.indexOf("\n", s); if (le < 0) le = v.length;
    var at, pre = "", post = "";
    if (v.slice(ls, le).trim() === "") {
      at = ls;
      if (ls > 0 && v.slice(0, ls).slice(-2) !== "\n\n") pre = "\n";
      replaceRange(ls, le, pre + text + (le < v.length && v[le + 1] !== "\n" ? "\n" : ""));
    } else {
      at = le;
      pre = "\n\n";
      post = le < v.length && v[le + 1] !== "\n" ? "\n" : "";
      replaceRange(le, le, pre + text + post);
    }
    var start = at + pre.length + (selFrom || 0);
    ta.setSelectionRange(start, start + (selLen || 0));
  }

  function region() {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd;
    var head = "#region(", title = "タイトル";
    if (s === e) { insertBlock(head + title + ")\n\n#endregion", head.length, title.length); return; }
    // 選んだ範囲を行ごと囲む
    var ls = v.lastIndexOf("\n", s - 1) + 1;
    var le = v.indexOf("\n", v[e - 1] === "\n" ? e - 1 : e); if (le < 0) le = v.length;
    var body = v.slice(ls, le);
    var text = head + title + ")\n" + body + "\n#endregion";
    replaceRange(ls, le, text);
    ta.setSelectionRange(ls + head.length, ls + head.length + title.length);
  }

  var pagePath = pv.getAttribute("data-path") || "";
  var partDialog = null;

  function openParts() {
    var caretAt = ta.selectionStart;
    if (!partDialog) {
      partDialog = document.createElement("dialog");
      partDialog.id = "part-picker";
      partDialog.className = "picker-dialog";
      partDialog.innerHTML = '<div class="picker-head"><strong>部品を入れる</strong><button type="button">閉じる</button></div>' +
        '<p class="note">プラグインが用意した部品（表や GUI など。Web では編集できず、いつも最新）を、カーソルの場所に入れます。</p>' +
        '<input type="search" class="part-search" placeholder="名前・概要・プラグインで探す"><div class="part-list"></div>';
      document.body.appendChild(partDialog);
      partDialog.querySelector(".picker-head button").addEventListener("click", function () { partDialog.close(); });
      partDialog.addEventListener("click", function (e) { if (e.target === partDialog) partDialog.close(); });
    }
    var list = partDialog.querySelector(".part-list");
    var search = partDialog.querySelector(".part-search");
    list.textContent = "読み込み中…";
    search.value = "";
    partDialog.showModal();
    search.focus();
    fetch("/api/parts?path=" + encodeURIComponent(pagePath)).then(function (r) { return r.json(); }).then(function (parts) {
      function draw() {
        var q = search.value.trim().toLowerCase();
        list.textContent = "";
        var shown = parts.filter(function (p) {
          return !q || (p.group + " " + p.name + " " + (p.summary || "")).toLowerCase().indexOf(q) >= 0;
        });
        if (!shown.length) {
          var n = document.createElement("p");
          n.className = "note";
          n.textContent = parts.length ? "見つかりません。" : "部品はまだありません。プラグインが部品を送ると、ここに出ます。";
          list.appendChild(n);
          return;
        }
        var groups = {};
        shown.forEach(function (p) { (groups[p.group] = groups[p.group] || []).push(p); });
        Object.keys(groups).forEach(function (g) {
          var d = document.createElement("details");
          d.className = "picker-group";
          d.open = true;
          var s = document.createElement("summary");
          s.textContent = g + "（" + groups[g].length + "）";
          d.appendChild(s);
          groups[g].forEach(function (p) {
            var b = document.createElement("button");
            b.type = "button";
            b.className = "part-item";
            var name = document.createElement("span");
            name.className = "part-name";
            name.textContent = p.name;
            b.appendChild(name);
            if (p.used) {
              var u = document.createElement("span");
              u.className = "part-used";
              u.textContent = "このページで使用中";
              b.appendChild(u);
            }
            var sm = document.createElement("span");
            sm.className = "part-summary";
            sm.textContent = p.summary || "（概要なし）";
            b.appendChild(sm);
            var where = document.createElement("span");
            where.className = "part-where" + (p.usedIn && p.usedIn.length ? "" : " unused");
            where.textContent = p.usedIn && p.usedIn.length
              ? "使っているページ: " + p.usedIn.join("、")
              : "⚠ どのページでも使われていません";
            b.appendChild(where);
            b.addEventListener("click", function () {
              partDialog.close();
              ta.focus();
              ta.setSelectionRange(caretAt, caretAt);
              insertBlock("#part(" + p.ref + ")");
            });
            d.appendChild(b);
          });
          list.appendChild(d);
        });
      }
      search.oninput = draw;
      draw();
    }).catch(function () { list.textContent = "一覧を読めませんでした。"; });
  }

  function insertMenu() {
    menu.textContent = "";
    var h = document.createElement("div");
    h.className = "ctx-title";
    h.textContent = "入れる";
    menu.appendChild(h);
    item("📑 目次（#contents）", function () { insertBlock("#contents"); });
    item("📄 ページ一覧（#ls）", function () { insertBlock("#ls"); });
    if (pagePath && pagePath !== "index") {
      item("📄 このページの下の一覧", function () { insertBlock("#ls(" + pagePath + ")"); });
    }
    item(ta.selectionStart !== ta.selectionEnd ? "▸ 選んだ範囲を折りたたむ" : "▸ 折りたたみ（#region）", region);
    menu.appendChild(document.createElement("hr"));
    item("🧩 部品…", openParts);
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

  // ---- 選んだ文字の書式（右クリックの「選んだとき」のメニュー） ----

  // 選んだ文字を mark で囲む。もう囲まれていれば外す（太字 ** と取り消し線 ~~）
  function toggleWrap(mark, sample) {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd, n = mark.length;
    var sel = v.slice(s, e);
    if (!sel) {
      replaceRange(s, s, mark + sample + mark);
      ta.setSelectionRange(s + n, s + n + sample.length);
      return;
    }
    if (sel.length >= 2 * n && sel.slice(0, n) === mark && sel.slice(-n) === mark) {
      var inner = sel.slice(n, -n);
      replaceRange(s, e, inner);
      ta.setSelectionRange(s, s + inner.length);
      return;
    }
    if (v.slice(s - n, s) === mark && v.slice(e, e + n) === mark) {
      replaceRange(s - n, e + n, sel);
      ta.setSelectionRange(s - n, s - n + sel.length);
      return;
    }
    replaceRange(s, e, mark + sel + mark);
    ta.setSelectionRange(s + n, s + n + sel.length);
  }

  // 文字の大きさ &size(px){..}。選んだ範囲を含む &size があれば、それを置き換える（px が null なら外す）
  var SIZE_SPAN = /&size\(\d*\)\{([^{}]*)\}/g;
  function textSize(px) {
    var v = ta.value, s = ta.selectionStart, e = ta.selectionEnd;
    var ls = v.lastIndexOf("\n", s - 1) + 1, le = v.indexOf("\n", s); if (le < 0) le = v.length;
    var line = v.slice(ls, le), m, hit = null;
    SIZE_SPAN.lastIndex = 0;
    while ((m = SIZE_SPAN.exec(line))) {
      if (ls + m.index <= s && e <= ls + m.index + m[0].length) { hit = m; break; }
    }
    if (hit) {
      var a = ls + hit.index, inner = hit[1];
      var rep = px ? "&size(" + px + "){" + inner + "}" : inner;
      replaceRange(a, a + hit[0].length, rep);
      var st = px ? a + rep.length - inner.length - 1 : a;
      ta.setSelectionRange(st, st + inner.length);
      return;
    }
    if (!px) return;
    var sel = v.slice(s, e) || "文字";
    var head = "&size(" + px + "){";
    replaceRange(s, e, head + sel + "}");
    ta.setSelectionRange(s + head.length, s + head.length + sel.length);
  }

  var SIZES = [["とても小さい", 10], ["小さい", 12], ["大きい", 20], ["とても大きい", 26], ["特大", 34]];
  function sizeMenu() {
    menu.textContent = "";
    var h = document.createElement("div");
    h.className = "ctx-title";
    h.textContent = "文字の大きさ";
    menu.appendChild(h);
    SIZES.forEach(function (z) {
      var b = document.createElement("button");
      b.type = "button";
      b.textContent = z[0] + "（" + z[1] + "）";
      b.style.fontSize = Math.min(z[1], 22) + "px";
      b.addEventListener("mousedown", function (e) { e.preventDefault(); });
      b.addEventListener("click", function () { hideMenu(); textSize(z[1]); });
      menu.appendChild(b);
    });
    menu.appendChild(document.createElement("hr"));
    item("大きさを戻す", function () { textSize(null); });
  }

  function headingMenu() {
    menu.textContent = "";
    var h = document.createElement("div");
    h.className = "ctx-title";
    h.textContent = "見出し（選んだ行）";
    menu.appendChild(h);
    item("大見出し（##）", function () { heading(2); });
    item("中見出し（###）", function () { heading(3); });
    item("小見出し（####）", function () { heading(4); });
  }

  // リンク。URL なら [文字](URL)、ページなら [[文字>ページ]]（同じ名前なら [[ページ]]）
  function link() {
    var s = ta.selectionStart, e = ta.selectionEnd;
    var sel = ta.value.slice(s, e).trim();
    var isUrl = /^https?:\/\/\S+$/.test(sel);
    var to = window.prompt("リンク先（ページの名前か、https:// で始まる URL）", isUrl ? sel : "");
    if (to === null) { ta.focus(); return; }
    to = to.trim();
    if (!to) { ta.focus(); return; }
    var text = ta.value.slice(s, e);
    if (!text) text = /^https?:\/\//.test(to) ? "リンク" : to;
    var rep, inner;
    if (/^https?:\/\//.test(to)) { rep = "[" + text + "](" + to + ")"; inner = 1; }
    else if (to === text.trim()) { rep = "[[" + to + "]]"; inner = 2; text = to; }
    else { rep = "[[" + text + ">" + to + "]]"; inner = 2; }
    replaceRange(s, e, rep);
    ta.setSelectionRange(s + inner, s + inner + text.length);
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
    // 書式（選んでいなければ、見本の文字を入れて選んだ状態にする）
    subItem("🎨 色 ▸", function () { palette("文字の色", TEXT_COLORS, textColor, false); });
    subItem("🔠 サイズ ▸", sizeMenu);
    item("𝐁 太字", function () { toggleWrap("**", "太字"); });
    item("S̶ 取り消し線", function () { toggleWrap("~~", "取り消し線"); });
    item("🔗 リンク", link);
    subItem("📑 見出し ▸", headingMenu);
    menu.appendChild(document.createElement("hr"));
    item("🖼 画像を貼る", openPicker);
    item(ta.value.slice(ta.selectionStart, ta.selectionEnd).indexOf("\t") >= 0 ? "▦ 選んだ範囲を表にする" : "▦ 表", table);
    subItem("＋ 入れる ▸", insertMenu);
    if (tableRow()) {
      menu.appendChild(document.createElement("hr"));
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
    showMenuAt(e);
  });

  function showMenuAt(e) {
    menu.style.display = "block";
    var x = Math.min(e.clientX, window.innerWidth - menu.offsetWidth - 4);
    var y = Math.min(e.clientY, window.innerHeight - menu.offsetHeight - 4);
    menu.style.left = x + "px";
    menu.style.top = y + "px";
  }
  document.addEventListener("click", hideMenu);
  document.addEventListener("scroll", hideMenu, true);
  document.addEventListener("keydown", function (e) { if (e.key === "Escape") hideMenu(); });
})();
