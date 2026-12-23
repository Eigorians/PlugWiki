// PlugWiki の編集欄（CodeMirror 6）。
// 書くのは今までと同じ Markdown の文字で、見た目だけをプレビューに近づける（記号は薄く残す）。
//   - 見出しはプレビューと同じ帯や線、太字・斜体・取り消し線・リンクはその見た目
//   - &color(..){..} は色、&size(n){..} はその大きさ。[[リンク]] はリンクの色
//   - 色・大きさ・太字・斜体・取り消し線の記号は隠す（計算は inline.js）
//   - 表は、カーソルが外にあるときだけプレビューと同じ表の絵にする（中に入ると元の文字）
// create(textarea) は textarea を隠して編集欄を置き、textarea と同じように使える小さな窓口（value / selectionStart / setSelectionRange など）を返す。
// 中身は毎回 textarea にも写すので、フォームの送信は今までどおり。
// 作り直すには plugwiki-core/editor-src で npm run build。

import { EditorView, keymap, Decoration, ViewPlugin, WidgetType, drawSelection } from "@codemirror/view";
import { EditorState, StateField, Prec } from "@codemirror/state";
import { defaultKeymap, history, historyKeymap } from "@codemirror/commands";
import { syntaxHighlighting, HighlightStyle, syntaxTree, ensureSyntaxTree, Language, defineLanguageFacet } from "@codemirror/language";
import { parser as mdParser, GFM } from "@lezer/markdown";
import { tags as t } from "@lezer/highlight";
import { COLOR, DIRECTIVE, spanCss, scanSpans, hiddenSpans, keepMarks, copyText, format, clearFormat, raw, COMMENT } from "./inline.js";
import { findLinks, linkText as linkMarkup, linkHref, isUrl } from "./links.js";

// Markdown（表・取り消し線などの GFM 付き）。@codemirror/lang-markdown は HTML の言語まで入って重いので、Lezer の解析器から直に作る
const markdownLang = new Language(defineLanguageFacet(), mdParser.configure(GFM), [], "markdown");

// ---- 文字の見た目（Markdown の記号は薄く） ----
const style = HighlightStyle.define([
  { tag: t.processingInstruction, class: "cm-md-mark" },
  { tag: t.strong, class: "cm-md-strong" },
  { tag: t.emphasis, class: "cm-md-em" },
  { tag: t.strikethrough, class: "cm-md-del" },
  { tag: t.link, class: "cm-md-link" },
  { tag: t.url, class: "cm-md-url" },
  { tag: t.monospace, class: "cm-md-code" },
  { tag: t.quote, class: "cm-md-quote" },
  { tag: t.contentSeparator, class: "cm-md-mark" },
  { tag: t.comment, class: "cm-md-mark" },
]);

// ---- 見出しの行（プレビューの h1〜h4 と同じ帯や線） ----
const headingLines = ViewPlugin.fromClass(class {
  constructor(view) { this.decorations = this.build(view); }
  update(u) { if (u.docChanged || u.viewportChanged || syntaxTree(u.startState) !== syntaxTree(u.state)) this.decorations = this.build(u.view); }
  build(view) {
    const out = [];
    for (const { from, to } of view.visibleRanges) {
      syntaxTree(view.state).iterate({
        from, to,
        enter(node) {
          const m = /^ATXHeading(\d)$/.exec(node.name);
          if (m) {
            const line = view.state.doc.lineAt(node.from);
            out.push(Decoration.line({ class: "cm-h cm-h" + Math.min(+m[1], 4) }).range(line.from));
          }
        },
      });
    }
    return Decoration.set(out, true);
  }
}, { decorations: (v) => v.decorations });

// ---- PlugWiki の書き方（&color / &size / [[リンク]] / 表のマスの色 / #part など） ----
const OPEN = /&(color|size)\(([^(){}]*)\)\{/g;
const CELL_STYLE = /(^|\|)(\s*)((?:(?:BGCOLOR|COLOR)\([^()]*\):\s*)+)/gi;

const dim = Decoration.mark({ class: "cm-md-mark" });
const directive = Decoration.mark({ class: "cm-pw-directive" });

const wikiSyntax = ViewPlugin.fromClass(class {
  constructor(view) { this.decorations = this.build(view); }
  update(u) { if (u.docChanged || u.viewportChanged) this.decorations = this.build(u.view); }
  build(view) {
    const out = [];
    const doc = view.state.doc;
    for (const { from, to } of view.visibleRanges) {
      for (let pos = from; pos <= to;) {
        const line = doc.lineAt(pos);
        const text = line.text, base = line.from;
        if (DIRECTIVE.test(text)) {
          if (text.length) out.push(directive.range(base, base + text.length));
        } else {
          scanSpans(text, (start, inner, close, kind, args) => {
            out.push(dim.range(base + start, base + inner));
            const css = spanCss(kind, args);
            if (css && close > inner) out.push(Decoration.mark({ attributes: { style: css } }).range(base + inner, base + close));
            out.push(dim.range(base + close, base + close + 1));
          });
          let m;
          if (text.indexOf("|") >= 0) {
            CELL_STYLE.lastIndex = 0;
            while ((m = CELL_STYLE.exec(text))) {
              const s = base + m.index + m[1].length + m[2].length;
              out.push(dim.range(s, s + m[3].length));
            }
          }
        }
        pos = line.to + 1;
      }
    }
    return Decoration.set(out, true);
  }
}, { decorations: (v) => v.decorations });

// ---- 色・大きさ・太字・斜体・取り消し線の記号を隠す ----
const hide = Decoration.replace({});
const hiddenMarks = ViewPlugin.fromClass(class {
  constructor(view) { this.decorations = this.build(view); }
  update(u) { if (u.docChanged || u.viewportChanged || syntaxTree(u.startState) !== syntaxTree(u.state)) this.decorations = this.build(u.view); }
  build(view) {
    const out = [];
    for (const { from, to } of view.visibleRanges) {
      for (const s of hiddenSpans(view.state, from, to)) {
        out.push(hide.range(s.from, s.innerFrom), hide.range(s.innerTo, s.to));
      }
    }
    return Decoration.set(out, true);
  }
}, { decorations: (v) => v.decorations });

// ---- 画像と絵文字：カーソルが外にあるときは絵にする（中に入ると元の文字） ----
const IMAGE_SIZE = /^(.*?)\s*\|\s*(\d{1,4})\s*(%|px)?(?:\s*[xX×]\s*(\d{1,4})\s*(?:px)?)?\s*$/;
const IMAGE = /!\[([^\]\n]*)\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)/g;
const EMOJI = /:([a-z0-9_\-]+(?:\.[a-z0-9_\-]+)*):/g;

// カーソルが中にあるか（前後の端にあるだけなら、絵のまま。端で Backspace / Delete を押すと、まとめて消える）
function touches(state, from, to) {
  return state.selection.ranges.some((r) => (r.empty ? r.from > from && r.from < to : r.from < to && r.to > from));
}

// カーソルを中（先頭から inside 文字目）に置いて、元の文字に戻す
function reveal(view, dom, inside) {
  return (e) => {
    e.preventDefault();
    const pos = view.posAtDOM(dom) + (inside || 0);
    view.dispatch({ selection: { anchor: Math.min(pos, view.state.doc.length) } });
    view.focus();
  };
}

// 絵の上の右クリックメニュー（画像など。表は表のメニューを使う）
let picMenu = null;
function showPicMenu(e, items) {
  if (!picMenu) {
    picMenu = document.createElement("div");
    picMenu.className = "ctx-menu";
    document.body.appendChild(picMenu);
    const hide = () => { picMenu.style.display = "none"; };
    document.addEventListener("click", hide);
    document.addEventListener("scroll", hide, true);
    document.addEventListener("keydown", (ev) => { if (ev.key === "Escape") hide(); });
  }
  picMenu.textContent = "";
  items.forEach((it) => {
    if (it === "-") { picMenu.appendChild(document.createElement("hr")); return; }
    const b = document.createElement("button");
    b.type = "button";
    b.textContent = it[0];
    b.disabled = it[2] === false;
    b.addEventListener("mousedown", (ev) => ev.preventDefault());
    b.addEventListener("click", (ev) => { ev.stopPropagation(); picMenu.style.display = "none"; it[1](); });
    picMenu.appendChild(b);
  });
  picMenu.style.display = "block";
  picMenu.style.left = Math.min(e.clientX, window.innerWidth - picMenu.offsetWidth - 4) + "px";
  picMenu.style.top = Math.min(e.clientY, window.innerHeight - picMenu.offsetHeight - 4) + "px";
}

// 画像はいつも画像のまま。横にドラッグすると大きさ（![説明|幅](..)）が変わる。右クリックで説明を変える
// 絵の読み込みや折りたたみの開け閉めで、あとから高さが変わったら、行の高さを測り直してもらう
// （測り直さないと、クリックした所とカーソルがずれる）。短いページでは本文全体の高さが変わらず、
// requestMeasure だけでは測り直さないので、印（mustMeasureContent）も付ける
function remeasure(view) {
  view.viewState.mustMeasureContent = view.viewState.mustMeasureContent || true;
  view.requestMeasure();
}
const watching = new WeakMap(); // 絵 → ResizeObserver
function watchHeight(view, dom) {
  if (typeof ResizeObserver !== "function") return;
  const ro = new ResizeObserver(() => remeasure(view));
  ro.observe(dom);
  watching.set(dom, ro);
}
function unwatchHeight(dom) {
  const ro = watching.get(dom);
  if (ro) ro.disconnect();
}

class ImageWidget extends WidgetType {
  constructor(url, alt, markup) { super(); this.url = url; this.alt = alt; this.markup = markup; }
  eq(o) { return o.markup === this.markup; }
  toDOM(view) {
    const self = this;
    const wrap = document.createElement("span");
    wrap.className = "cm-pw-imgwrap";
    const img = document.createElement("img");
    img.className = "cm-pw-img";
    img.src = this.url;
    img.draggable = false;
    const m = IMAGE_SIZE.exec(this.alt);
    const base = m ? m[1] : this.alt;
    img.alt = base;
    img.title = (base ? base + "：" : "") + "横にドラッグすると大きさが変わります";
    if (m) {
      const w = +m[2];
      if (m[3] === "%") img.style.width = Math.min(w, 100) + "%";
      else {
        img.style.width = w + "px";
        if (m[4]) img.style.height = +m[4] + "px";
      }
    }
    const handle = document.createElement("span");
    handle.className = "cm-pw-imghandle";
    const label = document.createElement("span");
    label.className = "cm-pw-imgsize";
    watchHeight(view, wrap);
    wrap.appendChild(img);
    wrap.appendChild(handle);
    wrap.appendChild(label);

    const drag = (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      const x0 = e.clientX, w0 = img.getBoundingClientRect().width;
      const maxW = Math.max(40, view.contentDOM.clientWidth - 40);
      let w = Math.round(w0);
      wrap.classList.add("cm-pw-resizing");
      const move = (ev) => {
        w = Math.max(16, Math.min(maxW, Math.round(w0 + ev.clientX - x0)));
        img.style.width = w + "px";
        img.style.height = "auto";
        label.textContent = w + "px";
      };
      const up = () => {
        window.removeEventListener("pointermove", move);
        window.removeEventListener("pointerup", up);
        wrap.classList.remove("cm-pw-resizing");
        label.textContent = "";
        if (w === Math.round(w0)) return;
        const from = view.posAtDOM(wrap);
        if (view.state.doc.sliceString(from, from + self.markup.length) !== self.markup) return;
        const next = self.markup.replace(/^!\[[^\]]*\]/, "![" + base + "|" + w + "]");
        view.dispatch({ changes: { from, to: from + self.markup.length, insert: next }, annotations: raw.of(true), userEvent: "input" });
      };
      window.addEventListener("pointermove", move);
      window.addEventListener("pointerup", up);
    };
    img.addEventListener("pointerdown", drag);
    handle.addEventListener("pointerdown", drag);

    // 本文の ![..](..) を書き換える（Ctrl+Z で戻せる）。書き換える前に、まだ同じ所にあるか確かめる
    const rewrite = (next) => {
      const from = view.posAtDOM(wrap);
      if (view.state.doc.sliceString(from, from + self.markup.length) !== self.markup) return;
      view.dispatch({ changes: { from, to: from + self.markup.length, insert: next }, annotations: raw.of(true), userEvent: next ? "input" : "delete" });
      view.focus();
    };
    const sizePart = m ? self.alt.slice(m[1].length) : ""; // "|200" など（前の空白も含む）
    wrap.addEventListener("contextmenu", (e) => {
      e.preventDefault();
      e.stopPropagation();
      showPicMenu(e, [
        ["✏ 説明を変える", () => {
          const v = window.prompt("画像の説明（画像が出ないときや、読み上げで使われます）", base);
          if (v === null) return;
          const alt = v.replace(/[\[\]\n|]/g, " ").trim() + sizePart;
          rewrite(self.markup.replace(/^!\[[^\]]*\]/, "![" + alt + "]"));
        }],
        ["↔ 大きさを元に戻す", () => rewrite(self.markup.replace(/^!\[[^\]]*\]/, "![" + base + "]")), !!m],
        "-",
        ["🗑 画像を消す", () => rewrite("")],
      ]);
    });
    return wrap;
  }
  destroy(dom) { unwatchHeight(dom); }
  ignoreEvent() { return true; }
}

class EmojiWidget extends WidgetType {
  constructor(name) { super(); this.name = name; }
  eq(o) { return o.name === this.name; }
  toDOM(view) {
    const img = document.createElement("img");
    img.className = "mc-emoji cm-pw-emoji";
    img.src = "/mc/" + this.name + ".png";
    img.alt = ":" + this.name + ":";
    img.title = ":" + this.name + ":";
    // 無い名前は、文字のまま
    img.addEventListener("error", () => { img.replaceWith(document.createTextNode(":" + this.name + ":")); });
    img.addEventListener("mousedown", reveal(view, img, 1));
    return img;
  }
  ignoreEvent() { return true; }
}

// コードの中では絵にしない
function inCode(state, pos) {
  for (let n = syntaxTree(state).resolveInner(pos, 1); n; n = n.parent) {
    if (n.name === "InlineCode" || n.name === "FencedCode" || n.name === "CodeBlock") return true;
  }
  return false;
}

const pictures = ViewPlugin.fromClass(class {
  constructor(view) { this.decorations = this.build(view); }
  update(u) { if (u.docChanged || u.viewportChanged || u.selectionSet) this.decorations = this.build(u.view); }
  build(view) {
    const out = [];
    const { state } = view;
    for (const { from, to } of view.visibleRanges) {
      for (let pos = from; pos <= to;) {
        const line = state.doc.lineAt(pos);
        const text = line.text, base = line.from;
        let m;
        IMAGE.lastIndex = 0;
        const taken = [];
        while ((m = IMAGE.exec(text))) {
          const s = base + m.index, e = s + m[0].length;
          taken.push([m.index, m.index + m[0].length]);
          if (inCode(state, s)) continue; // 画像は、カーソルが来ても文字に戻さない
          out.push(Decoration.replace({ widget: new ImageWidget(m[2], m[1], m[0]) }).range(s, e));
        }
        EMOJI.lastIndex = 0;
        while ((m = EMOJI.exec(text))) {
          const i = m.index, j = i + m[0].length;
          if (taken.some(([a, b]) => i < b && j > a)) continue;
          const s = base + i, e = base + j;
          if (touches(state, s, e) || inCode(state, s)) continue;
          out.push(Decoration.replace({ widget: new EmojiWidget(m[1]) }).range(s, e));
        }
        pos = line.to + 1;
      }
    }
    return Decoration.set(out, true);
  }
}, { decorations: (v) => v.decorations });

// ---- リンク：文字だけを出し、クリックすると「表示文字」と「リンク先」を直す画面を出す ----
class LinkWidget extends WidgetType {
  constructor(link) { super(); this.link = link; }
  eq(o) { return o.link.markup === this.link.markup; }
  toDOM(view) {
    const a = document.createElement("span");
    a.className = "cm-md-link cm-pw-link";
    a.innerHTML = inline(this.link.label).replace(/<\/?a>/g, "");
    a.title = "リンク先：" + this.link.target + "（クリックで直す）";
    a.addEventListener("click", (e) => {
      if (e.button !== 0 || !view.state.selection.main.empty) return; // ドラッグで選んだとき
      const from = view.posAtDOM(a);
      openLinkBox(view, a.getBoundingClientRect(), { ...this.link, from, to: from + this.link.markup.length });
    });
    return a;
  }
  ignoreEvent() { return false; }
}

const linkPictures = ViewPlugin.fromClass(class {
  constructor(view) { this.decorations = this.build(view); }
  update(u) { if (u.docChanged || u.viewportChanged || syntaxTree(u.startState) !== syntaxTree(u.state)) this.decorations = this.build(u.view); }
  build(view) {
    const out = [], { state } = view;
    for (const { from, to } of view.visibleRanges) {
      for (let pos = from; pos <= to;) {
        const line = state.doc.lineAt(pos);
        if (!DIRECTIVE.test(line.text) && !COMMENT.test(line.text)) {
          for (const l of findLinks(line.text)) {
            if (inCode(state, line.from + l.from)) continue;
            out.push(Decoration.replace({ widget: new LinkWidget(l) }).range(line.from + l.from, line.from + l.to));
          }
        }
        pos = line.to + 1;
      }
    }
    return Decoration.set(out, true);
  }
}, { decorations: (v) => v.decorations });

let closeLinkBox = null;
let pageNames = null; // リンク先の候補（ページの一覧）
function loadPageNames() {
  if (!pageNames) {
    pageNames = fetch("/api/pages").then((r) => (r.ok ? r.json() : Promise.reject(r.status)));
    pageNames.catch(() => { pageNames = null; });
  }
  return pageNames;
}

// link: { from, to, label, target, title, markup }。markup が無ければ、from〜to を新しいリンクにする
function openLinkBox(view, rect, link) {
  if (closeLinkBox) closeLinkBox();
  const before = view.state.sliceDoc(link.from, link.to);
  const box = document.createElement("div");
  box.className = "link-box";
  box.setAttribute("role", "dialog");
  box.setAttribute("aria-label", "リンク");
  const field = (name, value, hint) => {
    const label = document.createElement("label");
    const input = document.createElement("input");
    label.textContent = name;
    input.type = "text";
    input.value = value;
    input.placeholder = hint;
    input.autocomplete = "off";
    label.appendChild(input);
    box.appendChild(label);
    return input;
  };
  const text = field("表示文字", link.label, "空なら、リンク先と同じ");
  const target = field("リンク先", link.target, "ページの名前か、https:// で始まる URL");
  const list = document.createElement("datalist");
  list.id = "link-box-pages";
  target.setAttribute("list", list.id);
  const note = document.createElement("div");
  note.className = "link-box-note";
  const row = document.createElement("div");
  row.className = "link-box-buttons";
  box.append(list, note, row);

  let known = null;
  const check = () => {
    const to = target.value.trim();
    save.disabled = !to;
    open.disabled = !to;
    note.textContent = known && to && !isUrl(to) && !/^[/#]/.test(to) && !known.has(to) ? "まだ無いページです" : "";
  };
  const close = () => {
    if (closeLinkBox !== close) return;
    closeLinkBox = null;
    document.removeEventListener("mousedown", outside, true);
    box.remove();
  };
  const outside = (e) => { if (!box.contains(e.target)) close(); };
  const write = (insert) => {
    close();
    // 開いているあいだに本文が変わっていたら、何もしない
    if (view.state.sliceDoc(link.from, link.to) !== before) return;
    if (insert !== before) view.dispatch({ changes: { from: link.from, to: link.to, insert }, selection: { anchor: link.from + insert.length }, userEvent: "input", annotations: link.markup ? raw.of(true) : [] });
    view.focus();
  };
  const button = (name, fn, cls) => {
    const b = document.createElement("button");
    b.type = "button";
    b.textContent = name;
    if (cls) b.className = cls;
    b.addEventListener("click", fn);
    row.appendChild(b);
    return b;
  };
  const done = () => {
    if (!target.value.trim()) return;
    if (link.markup && text.value === link.label && target.value === link.target) { write(before); return; }
    write(linkMarkup(text.value, target.value, link.title));
  };
  const save = button(link.markup ? "保存" : "入れる", done, "primary");
  const open = button("↗ 開く", () => window.open(linkHref(target.value.trim()), "_blank", "noopener"));
  if (link.markup) button("リンクを外す", () => write(text.value || link.label));
  button("やめる", () => { close(); view.focus(); });
  box.addEventListener("keydown", (e) => {
    if (e.isComposing) return; // 日本語の変換を決める Enter
    if (e.key === "Escape") { e.preventDefault(); close(); view.focus(); }
    else if (e.key === "Enter" && e.target.tagName === "INPUT") { e.preventDefault(); done(); }
  });
  target.addEventListener("input", check);

  document.body.appendChild(box);
  const x = Math.max(8, Math.min(rect.left, window.innerWidth - box.offsetWidth - 8));
  const under = rect.bottom + 6;
  box.style.left = x + "px";
  box.style.top = (under + box.offsetHeight + 8 <= window.innerHeight ? under : Math.max(8, rect.top - box.offsetHeight - 6)) + "px";
  document.addEventListener("mousedown", outside, true);
  closeLinkBox = close;
  check();
  const first = link.markup || !link.label ? text : target;
  first.focus();
  first.select();
  loadPageNames().then((pages) => {
    known = new Set(pages.map((p) => p.path));
    pages.forEach((p) => {
      const o = document.createElement("option");
      o.value = p.path;
      if (p.title !== p.path) o.label = p.title;
      list.appendChild(o);
    });
    check();
  }, () => {});
}

// ---- 部品・インベントリ・ページ一覧：カーソルが外にあるときは、サーバーで描いた絵にする ----
// 同じ文字は一度だけ描いてもらう（/api/preview。1 分に頼める数に限りがあるので覚えておく）
const rendered = new Map();
let pagePath = "";

function serverHtml(text) {
  let p = rendered.get(text);
  if (!p) {
    p = fetch("/api/preview", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ text: text, path: pagePath }),
    }).then((r) => (r.ok ? r.text() : Promise.reject(r.status)));
    p.catch(() => rendered.delete(text));
    rendered.set(text, p);
    if (rendered.size > 200) rendered.delete(rendered.keys().next().value);
  }
  return p;
}

class ServerWidget extends WidgetType {
  // below: 文字の下に、いつも出しておく（部品・ページ一覧）。false なら文字と入れ替え、クリックで文字に戻す（インベントリ）
  constructor(text, kind, below) { super(); this.text = text; this.kind = kind; this.below = !!below; }
  eq(o) { return o.text === this.text && o.below === this.below; }
  toDOM(view) {
    const box = document.createElement("div");
    box.className = "cm-pw-block wiki-body" + (this.below ? " cm-pw-below" : "");
    if (!this.below) box.title = "クリックすると、元の文字を直せます";
    box.textContent = "（" + this.kind + "を描いています…）";
    watchHeight(view, box);
    serverHtml(this.text).then(
      (html) => { box.innerHTML = html; },
      () => { box.textContent = this.text; box.classList.add("cm-pw-failed"); },
    );
    if (!this.below) {
      box.addEventListener("mousedown", (e) => {
        if (e.target.closest && e.target.closest("summary")) return; // 折りたたみの開け閉めはそのまま
        reveal(view, box)(e);
      });
    }
    return box;
  }
  destroy(dom) { unwatchHeight(dom); }
  get estimatedHeight() { return 120; }
  ignoreEvent() { return true; }
}

const PART_LINE = /^\s*#(part|ls)\b.*$/;

// 部品の行（#part(...) / #ls）を、行の端からの Backspace / Delete 1 回で、行ごと消す（下の絵も一緒に消える）
function deletePartLine(view, backward) {
  const { state } = view;
  const r = state.selection.main;
  if (!r.empty) return false;
  const line = state.doc.lineAt(r.from);
  if (!PART_LINE.test(line.text)) return false;
  if (backward ? r.from !== line.to : r.from !== line.from) return false;
  // 行と、その前（無ければ後ろ）の改行を消す
  const from = line.from > 0 ? line.from - 1 : line.from;
  const to = line.from > 0 ? line.to : Math.min(line.to + 1, state.doc.length);
  view.dispatch({ changes: { from, to }, selection: { anchor: from }, annotations: raw.of(true), userEvent: "delete", scrollIntoView: true });
  return true;
}
const partKeys = Prec.high(keymap.of([
  { key: "Backspace", run: (v) => deletePartLine(v, true) },
  { key: "Delete", run: (v) => deletePartLine(v, false) },
]));

// ---- 表：いつもプレビューと同じ表で出す ----
function esc(s) {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

// 太字・取り消し線・コード・リンク（&color / &size は inline で先に処理する）
function plain(s) {
  let h = esc(s);
  h = h.replace(/`([^`]+)`/g, "<code>$1</code>");
  h = h.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
  h = h.replace(/~~([^~]+)~~/g, "<del>$1</del>");
  h = h.replace(/(^|[^*])\*([^*]+)\*/g, "$1<em>$2</em>");
  h = h.replace(/\[\[([^\[\]]+)\]\]/g, (_, inner) => {
    const gt = inner.indexOf("&gt;");
    return "<a>" + (gt >= 0 ? inner.slice(0, gt) : inner) + "</a>";
  });
  h = h.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, "<a>$1</a>");
  return h;
}

function inline(s) {
  OPEN.lastIndex = 0;
  const m = OPEN.exec(s);
  if (!m) return plain(s);
  let depth = 1, i = m.index + m[0].length;
  for (; i < s.length; i++) {
    if (s[i] === "{") depth++;
    else if (s[i] === "}" && --depth === 0) break;
  }
  if (i >= s.length) return plain(s);
  const css = spanCss(m[1], m[2]);
  const inner = inline(s.slice(m.index + m[0].length, i));
  return plain(s.slice(0, m.index)) + (css ? '<span style="' + esc(css) + '">' + inner + "</span>" : inner) + inline(s.slice(i + 1));
}

function cells(line) {
  let s = line.trim();
  if (s.startsWith("|")) s = s.slice(1);
  if (s.endsWith("|") && !s.endsWith("\\|")) s = s.slice(0, -1);
  const out = [];
  let cur = "";
  for (let i = 0; i < s.length; i++) {
    if (s[i] === "\\" && s[i + 1] === "|") { cur += "|"; i++; continue; }
    if (s[i] === "|") { out.push(cur); cur = ""; continue; }
    cur += s[i];
  }
  out.push(cur);
  return out.map((c) => c.trim());
}

function cellHtml(tag, raw, align) {
  let text = raw, color = null, bg = null, m;
  const re = /^\s*(BGCOLOR|COLOR)\(([^()]*)\):/i;
  while ((m = re.exec(text))) {
    const c = m[2].trim();
    if (COLOR.test(c)) { if (m[1].toUpperCase() === "BGCOLOR") bg = c; else color = c; }
    text = text.slice(m[0].length);
  }
  const css = [];
  if (align) css.push("text-align:" + align);
  if (color) css.push("color:" + color);
  if (bg) css.push("background-color:" + bg);
  return "<" + tag + (css.length ? ' style="' + css.join(";") + '"' : "") + ">" + inline(text.trim()) + "</" + tag + ">";
}

// ---- 表の編集：いつも表のまま。マスをクリックして書き換え、右クリックで行と列を足す・消す ----

// 表の文字 → { head: [..], delim: [..], rows: [[..], ..] }（マスの中身は元の文字のまま。\| は | に戻す）
function parseTable(text) {
  const lines = text.split("\n").filter((l) => l.trim() !== "");
  const head = cells(lines[0] || "");
  const delim = cells(lines[1] || "").map((c) => c || "---");
  const rows = lines.slice(2).map(cells);
  const n = Math.max(head.length, delim.length, ...rows.map((r) => r.length));
  const pad = (r, f) => { while (r.length < n) r.push(f); return r; };
  return { head: pad(head, ""), delim: pad(delim, "---"), rows: rows.map((r) => pad(r, "")) };
}

function cellText(s) { return s.replace(/\r?\n/g, " ").replace(/\|/g, "\\|").trim(); }

function tableText(t) {
  const line = (r) => "| " + r.map(cellText).join(" | ") + " |";
  return [line(t.head), "| " + t.delim.join(" | ") + " |", ...t.rows.map(line)].join("\n");
}

// 書き換えたあと、作り直した表でどのマスに入るか
let pendingFocus = null;
let tableMenu = null;

const CELL_BG = [["赤", "#ffe0e0"], ["黄", "#fff3c4"], ["緑", "#e0f5e0"], ["青", "#dde8ff"], ["灰", "#eeeeee"]];
const CELL_PREFIX = /^\s*((?:(?:BGCOLOR|COLOR)\([^()]*\):\s*)*)/i;

function setBg(raw, color) {
  const m = CELL_PREFIX.exec(raw);
  const rest = raw.slice(m[0].length);
  const kept = m[1].replace(/BGCOLOR\([^()]*\):\s*/gi, "");
  return (color ? "BGCOLOR(" + color + "):" : "") + kept + rest;
}

function hideTableMenu() { if (tableMenu) tableMenu.style.display = "none"; }

class TableWidget extends WidgetType {
  constructor(text) { super(); this.text = text; }
  destroy(dom) { unwatchHeight(dom); }
  eq(other) { return other.text === this.text; }

  toDOM(view) {
    const t = parseTable(this.text);
    const aligns = t.delim.map((c) => {
      const l = c.trim().startsWith(":"), r = c.trim().endsWith(":");
      return l && r ? "center" : r ? "right" : l ? "left" : null;
    });
    const box = document.createElement("div");
    box.className = "cm-pw-table wiki-body";
    const table = document.createElement("table");
    const all = [t.head, ...t.rows]; // 0 が見出しの行
    const html = (tag, raw, align) => {
      const wrap = document.createElement("table");
      wrap.innerHTML = "<tr>" + cellHtml(tag, raw, align) + "</tr>";
      return wrap.querySelector(tag);
    };
    const cellsDom = [];
    all.forEach((row, r) => {
      const tr = document.createElement("tr");
      cellsDom[r] = [];
      row.forEach((raw, c) => {
        const td = html(r === 0 ? "th" : "td", raw, aligns[c]);
        td.dataset.r = r;
        td.dataset.c = c;
        td.title = "クリックで書き換え、右クリックで行や列を足す・消す";
        tr.appendChild(td);
        cellsDom[r][c] = td;
      });
      if (r === 0) { const th = document.createElement("thead"); th.appendChild(tr); table.appendChild(th); }
      else { let tb = table.tBodies[0]; if (!tb) { tb = document.createElement("tbody"); table.appendChild(tb); } tb.appendChild(tr); }
    });
    box.appendChild(table);
    watchHeight(view, box);

    const self = this;
    const start = () => view.posAtDOM(box);
    // 表を書き換える（Ctrl+Z で戻せる）。focus があれば、作り直した表のそのマスに入る
    const commit = (nt, focus) => {
      const from = start();
      const text = nt ? tableText(nt) : "";
      pendingFocus = focus && nt ? { from, r: focus.r, c: focus.c } : null;
      if (!nt) {
        // 表をまるごと消す（後ろの改行も）
        const end = Math.min(from + self.text.length + 1, view.state.doc.length);
        view.dispatch({ changes: { from, to: end }, annotations: raw.of(true), userEvent: "delete" });
        view.focus();
        return;
      }
      if (text !== self.text) view.dispatch({ changes: { from, to: from + self.text.length, insert: text }, annotations: raw.of(true), userEvent: "input" });
      else if (focus) focusCell(focus.r, focus.c);
    };
    const model = () => parseTable(self.text);
    const rawAt = (r, c) => (r === 0 ? t.head[c] : t.rows[r - 1][c]);

    let editing = null; // { td, r, c, before }
    function focusCell(r, c) {
      const row = cellsDom[Math.max(0, Math.min(r, cellsDom.length - 1))];
      const td = row && row[Math.max(0, Math.min(c, row.length - 1))];
      if (td) td.focus();
    }
    // マスを書き換え中は、元の文字（&color(..){..} などもそのまま）を出す
    function begin(td) {
      if (editing && editing.td === td) return;
      const r = +td.dataset.r, c = +td.dataset.c;
      editing = { td, r, c, before: rawAt(r, c) };
      td.textContent = editing.before;
      td.classList.add("cm-pw-editing");
      const sel = window.getSelection(), range = document.createRange();
      range.selectNodeContents(td);
      range.collapse(false);
      sel.removeAllRanges();
      sel.addRange(range);
    }
    // 書き換えを確かめる。move があれば、そのマスへ移る
    function end(save, move) {
      if (!editing) return;
      const { td, r, c, before } = editing;
      editing = null;
      td.classList.remove("cm-pw-editing");
      const now = td.textContent.replace(/\r?\n/g, " ");
      if (save && now !== before) {
        const nt = model();
        if (r === 0) nt.head[c] = now; else nt.rows[r - 1][c] = now;
        commit(nt, move);
        return;
      }
      // 変えていなければ、見た目に戻す
      const fresh = html(r === 0 ? "th" : "td", before, aligns[c]);
      td.innerHTML = fresh.innerHTML;
      if (move) focusCell(move.r, move.c);
    }

    all.forEach((row, r) => row.forEach((_, c) => {
      const td = cellsDom[r][c];
      try { td.contentEditable = "plaintext-only"; } catch (e) { td.contentEditable = "true"; }
      if (td.contentEditable !== "plaintext-only") td.contentEditable = "true";
      td.spellcheck = false;
      td.addEventListener("focus", () => begin(td));
      td.addEventListener("blur", () => end(true, null));
      td.addEventListener("paste", (e) => {
        e.preventDefault();
        const s = (e.clipboardData && e.clipboardData.getData("text/plain")) || "";
        document.execCommand("insertText", false, s.replace(/\r?\n/g, " "));
      });
      td.addEventListener("keydown", (e) => {
        const rows = cellsDom.length, cols = cellsDom[0].length;
        if (e.key === "Escape") {
          e.preventDefault();
          if (editing) td.textContent = editing.before;
          td.blur();
          view.focus();
        } else if (e.key === "Enter" && !e.isComposing) {
          e.preventDefault();
          // 下のマスへ。いちばん下なら、行を足してそこへ
          if (r + 1 < rows) end(true, { r: r + 1, c });
          else {
            const now = td.textContent.replace(/\r?\n/g, " ");
            const nt = model();
            if (r === 0) nt.head[c] = now; else nt.rows[r - 1][c] = now;
            nt.rows.push(nt.head.map(() => ""));
            editing = null;
            commit(nt, { r: r + 1, c });
          }
        } else if (e.key === "Tab") {
          e.preventDefault();
          let nr = r, nc = c + (e.shiftKey ? -1 : 1);
          if (nc >= cols) { nc = 0; nr++; }
          if (nc < 0) { nc = cols - 1; nr--; }
          if (nr < 0 || nr >= rows) { end(true, null); view.focus(); return; }
          end(true, { r: nr, c: nc });
        }
      });
      td.addEventListener("contextmenu", (e) => {
        e.preventDefault();
        e.stopPropagation();
        openMenu(e, r, c);
      });
    }));

    function openMenu(e, r, c) {
      if (!tableMenu) {
        tableMenu = document.createElement("div");
        tableMenu.className = "ctx-menu";
        document.body.appendChild(tableMenu);
        document.addEventListener("click", hideTableMenu);
        document.addEventListener("scroll", hideTableMenu, true);
        document.addEventListener("keydown", (ev) => { if (ev.key === "Escape") hideTableMenu(); });
      }
      const menu = tableMenu;
      const finishEdit = () => { if (editing) { const td = editing.td; end(true, null); td.blur(); } };
      const item = (label, fn, enabled) => {
        const b = document.createElement("button");
        b.type = "button";
        b.textContent = label;
        b.disabled = enabled === false;
        b.addEventListener("mousedown", (ev) => ev.preventDefault());
        b.addEventListener("click", (ev) => { ev.stopPropagation(); hideTableMenu(); finishEdit(); fn(); });
        menu.appendChild(b);
      };
      const hr = () => menu.appendChild(document.createElement("hr"));
      const build = () => {
        menu.textContent = "";
        const cols = t.head.length, body = t.rows.length;
        item("⬇ 下に行を足す", () => { const nt = model(); nt.rows.splice(r, 0, nt.head.map(() => "")); commit(nt, { r: r + 1, c }); });
        item("⬆ 上に行を足す", () => { const nt = model(); nt.rows.splice(r - 1, 0, nt.head.map(() => "")); commit(nt, { r, c }); }, r > 0);
        item("➡ 右に列を足す", () => {
          const nt = model();
          nt.head.splice(c + 1, 0, ""); nt.delim.splice(c + 1, 0, "---"); nt.rows.forEach((row) => row.splice(c + 1, 0, ""));
          commit(nt, { r, c: c + 1 });
        });
        item("⬅ 左に列を足す", () => {
          const nt = model();
          nt.head.splice(c, 0, ""); nt.delim.splice(c, 0, "---"); nt.rows.forEach((row) => row.splice(c, 0, ""));
          commit(nt, { r, c });
        });
        hr();
        item("🗑 この行を消す", () => { const nt = model(); nt.rows.splice(r - 1, 1); commit(nt, null); }, r > 0);
        item("🗑 この列を消す", () => {
          const nt = model();
          nt.head.splice(c, 1); nt.delim.splice(c, 1); nt.rows.forEach((row) => row.splice(c, 1));
          commit(nt, null);
        }, cols > 1);
        hr();
        const bg = document.createElement("button");
        bg.type = "button";
        bg.textContent = "🎨 マスの背景色 ▸";
        bg.addEventListener("mousedown", (ev) => ev.preventDefault());
        bg.addEventListener("click", (ev) => { ev.stopPropagation(); palette(false); });
        menu.appendChild(bg);
        if (r > 0) {
          const rb = document.createElement("button");
          rb.type = "button";
          rb.textContent = "🎨 行の背景色 ▸";
          rb.addEventListener("mousedown", (ev) => ev.preventDefault());
          rb.addEventListener("click", (ev) => { ev.stopPropagation(); palette(true); });
          menu.appendChild(rb);
        }
        hr();
        item("✖ 表をまるごと消す", () => { if (window.confirm("この表をまるごと消しますか？（Ctrl+Z で戻せます）")) commit(null); }, true);
        void body;
      };
      const palette = (wholeRow) => {
        menu.textContent = "";
        const title = document.createElement("div");
        title.className = "ctx-title";
        title.textContent = wholeRow ? "行の背景色" : "マスの背景色";
        menu.appendChild(title);
        const apply = (color) => {
          const nt = model();
          const row = r === 0 ? nt.head : nt.rows[r - 1];
          row.forEach((raw, i) => { if (wholeRow || i === c) row[i] = setBg(raw, color); });
          commit(nt, null);
        };
        CELL_BG.forEach(([name, color]) => {
          const b = document.createElement("button");
          b.type = "button";
          const sw = document.createElement("span");
          sw.className = "ctx-swatch";
          sw.style.background = color;
          b.appendChild(sw);
          b.appendChild(document.createTextNode(name));
          b.addEventListener("mousedown", (ev) => ev.preventDefault());
          b.addEventListener("click", (ev) => { ev.stopPropagation(); hideTableMenu(); finishEdit(); apply(color); });
          menu.appendChild(b);
        });
        hr();
        item("色を消す", () => apply(null));
      };
      build();
      menu.style.display = "block";
      menu.style.left = Math.min(e.clientX, window.innerWidth - menu.offsetWidth - 4) + "px";
      menu.style.top = Math.min(e.clientY, window.innerHeight - menu.offsetHeight - 4) + "px";
    }

    // 作り直したあと、決めておいたマスに入る
    if (pendingFocus) {
      const pf = pendingFocus;
      setTimeout(() => {
        if (pendingFocus !== pf || !box.isConnected) return;
        if (view.posAtDOM(box) !== pf.from) return;
        pendingFocus = null;
        focusCell(pf.r, pf.c);
      }, 0);
    }
    return box;
  }
  ignoreEvent() { return true; }
}

function buildTables(state) {
  const tree = ensureSyntaxTree(state, state.doc.length, 200) || syntaxTree(state);
  const out = [];
  const sel = state.selection.ranges;
  tree.iterate({
    enter(node) {
      if (node.name === "FencedCode") {
        const first = state.doc.lineAt(node.from);
        if (/^\s*(```|~~~)\s*inventory\b/i.test(first.text)) {
          const last = state.doc.lineAt(node.to);
          if (!sel.some((r) => r.from <= last.to && r.to >= first.from)) {
            const text = state.doc.sliceString(first.from, last.to);
            out.push(Decoration.replace({ widget: new ServerWidget(text, "インベントリ"), block: true }).range(first.from, last.to));
          }
        }
        return false;
      }
      if (node.name === "Paragraph") {
        // #part(...) / #ls だけの行：文字はそのまま残し、その下にいつも絵を出す（開け閉めしない）
        for (let pos = node.from; pos <= node.to;) {
          const line = state.doc.lineAt(pos);
          const m = PART_LINE.exec(line.text);
          if (m) {
            out.push(Decoration.widget({ widget: new ServerWidget(line.text.trim(), m[1] === "part" ? "部品" : "ページ一覧", true), block: true, side: 1 }).range(line.to));
          }
          pos = line.to + 1;
        }
        return false;
      }
      if (node.name !== "Table") return;
      const first = state.doc.lineAt(node.from);
      const last = state.doc.lineAt(Math.max(node.from, node.to - (state.doc.sliceString(node.to - 1, node.to) === "\n" ? 1 : 0)));
      const from = first.from, to = last.to;
      // 表は、いつも表のまま（カーソルが来ても文字に戻さない）
      out.push(Decoration.replace({ widget: new TableWidget(state.doc.sliceString(from, to)), block: true }).range(from, to));
      return false;
    },
  });
  return Decoration.set(out, true);
}

const tables = StateField.define({
  create: buildTables,
  update(deco, tr) { return tr.docChanged || tr.selection ? buildTables(tr.state) : deco.map(tr.changes); },
  provide: (f) => EditorView.decorations.from(f),
});

// ---- textarea の代わりに置く ----
const DOM_EVENTS = ["paste", "drop", "dragover", "contextmenu", "keyup", "click", "focus", "mousedown", "keydown"];

export function create(textarea, opts) {
  pagePath = (opts && opts.path) || "";
  const listeners = { input: [], caret: [] };
  const domListeners = {};
  const handlers = {};
  DOM_EVENTS.forEach((type) => {
    domListeners[type] = [];
    handlers[type] = (e) => {
      domListeners[type].forEach((fn) => fn(e));
      return e.defaultPrevented;
    };
  });

  const wrap = document.createElement("div");
  wrap.className = "editor-cm";
  textarea.parentNode.insertBefore(wrap, textarea);
  textarea.style.display = "none";

  const view = new EditorView({
    parent: wrap,
    state: EditorState.create({
      doc: textarea.value,
      extensions: [
        history(),
        drawSelection(),
        keymap.of([...defaultKeymap, ...historyKeymap]),
        markdownLang,
        syntaxHighlighting(style),
        headingLines,
        wikiSyntax,
        tables,
        pictures,
        hiddenMarks,
        linkPictures,
        EditorView.atomicRanges.of((v) => (v.plugin(linkPictures) ? v.plugin(linkPictures).decorations : Decoration.none)),
        keepMarks,
        EditorView.clipboardOutputFilter.of(copyText),
        // 絵になっている画像・絵文字はひとかたまり（カーソルは飛び越え、Backspace / Delete でまるごと消える）
        EditorView.atomicRanges.of((v) => (v.plugin(pictures) ? v.plugin(pictures).decorations : Decoration.none)),
        EditorView.atomicRanges.of((v) => (v.plugin(hiddenMarks) ? v.plugin(hiddenMarks).decorations : Decoration.none)),
        partKeys,
        EditorView.lineWrapping,
        EditorView.contentAttributes.of({ spellcheck: "false", "aria-label": "本文" }),
        EditorView.domEventHandlers(handlers),
        EditorView.updateListener.of((u) => {
          if (u.docChanged) {
            textarea.value = u.state.doc.toString();
            listeners.input.forEach((fn) => fn());
          }
          if (u.docChanged || u.selectionSet) listeners.caret.forEach((fn) => fn());
        }),
      ],
    }),
  });

  // editor.js からは textarea と同じように使う
  return {
    isCM: true,
    view,
    dom: wrap,
    get value() { return view.state.doc.toString(); },
    set value(v) { view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: v } }); },
    get selectionStart() { return view.state.selection.main.from; },
    get selectionEnd() { return view.state.selection.main.to; },
    hasFocus() { return view.hasFocus; },
    setSelectionRange(a, b) {
      const len = view.state.doc.length;
      a = Math.max(0, Math.min(a, len));
      b = Math.max(0, Math.min(b == null ? a : b, len));
      view.dispatch({ selection: { anchor: a, head: b }, scrollIntoView: true });
    },
    // 書き換え（Ctrl+Z で戻せる）
    replace(start, end, text) {
      view.dispatch({
        changes: { from: start, to: end, insert: text },
        selection: { anchor: start + text.length },
        annotations: raw.of(true), userEvent: "input",
        scrollIntoView: true,
      });
    },
    // 書式を付ける・変える・外す（kind: color / size / strong / em / del）。外すものが無ければ何もしない
    format(kind, value, sample) {
      const spec = format(view.state, kind, value, sample);
      if (spec) view.dispatch({ ...spec, annotations: raw.of(true), userEvent: "input", scrollIntoView: true });
      view.focus();
    },
    // 選んだ範囲に、外せる書式があるか
    canClearFormat() { return clearFormat(view.state) !== null; },
    clearFormat() {
      const spec = clearFormat(view.state);
      if (spec) view.dispatch({ ...spec, annotations: raw.of(true), userEvent: "input", scrollIntoView: true });
      view.focus();
    },
    // 選んだ文字（無ければカーソルの所）をリンクにする画面を出す
    editLink() {
      const { from, to } = view.state.selection.main;
      const sel = copyText(view.state.sliceDoc(from, to), view.state).replace(/\n/g, " ").trim();
      const at = view.coordsAtPos(from) || view.dom.getBoundingClientRect();
      openLinkBox(view, at, { from, to, label: isUrl(sel) ? "" : sel, target: isUrl(sel) ? sel : "", title: "" });
    },
    setRangeText(text, start, end) { this.replace(start, end, text); },
    focus() { view.focus(); },
    select() { view.dispatch({ selection: { anchor: 0, head: view.state.doc.length } }); view.focus(); },
    getAttribute(name) { return textarea.getAttribute(name); },
    addEventListener(type, fn) {
      if (listeners[type]) listeners[type].push(fn);
      else if (domListeners[type]) domListeners[type].push(fn);
      else view.contentDOM.addEventListener(type, fn);
    },
  };
}
