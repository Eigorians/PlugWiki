// 文字の書式（色・大きさ・太字・斜体・取り消し線）の記号を隠すための計算。画面（DOM）は使わない。
// 本文に書くのは今までどおり &color(red){文字} や **文字** で、編集欄では記号を隠して見た目だけにする。
// 隠した記号で困らないように、
//   - カーソルは記号の外側に置く（端で書いた文字は、ふつうの文字になる）
//   - 消すときは記号だけを消さない。中の文字が全部無くなったら、記号も一緒に消す
//   - 付ける・外すときは、重なった書式や、はみ出した範囲でも、記号の組が崩れないようにする
import { EditorState, EditorSelection, Annotation, Transaction, findClusterBreak } from "@codemirror/state";
import { syntaxTree, ensureSyntaxTree } from "@codemirror/language";
import { findLinks } from "./links.js";

export const COLOR = /^(#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?|[a-zA-Z]{1,20})$/;
const OPEN = /&(color|size)\(([^(){}]*)\)\{/g;
export const DIRECTIVE = /^\s*#(?:part|region|endregion|include|ref|contents|app)\b.*$/i;
export const COMMENT = /^\s*\/\//;
const PICTURE = /!\[[^\]\n]*\]\(\s*<?[^)\s>]+>?(?:\s+"[^"]*")?\s*\)|:[a-z0-9_\-]+(?:\.[a-z0-9_\-]+)*:/g;
const LINE_PREFIX = /^\s*(?:(?:#{1,6}|[-*+]|\d+[.)])\s+|>\s*)*/;
const MD = { StrongEmphasis: "strong", Emphasis: "em", Strikethrough: "del" };
const MARKS = { strong: "**", em: "*", del: "~~" };

// メニューや表など、書き換える文字を自分で決めている変更に付ける（下の手直しをしない）
export const raw = Annotation.define();

export function spanCss(kind, args) {
  if (kind === "size") {
    const n = parseInt(args, 10);
    return n >= 8 && n <= 64 ? "font-size:" + n + "px" : "";
  }
  const [c, bg] = args.split(",").map((s) => (s || "").trim());
  const css = [];
  if (c && COLOR.test(c)) css.push("color:" + c);
  if (bg && COLOR.test(bg)) css.push("background-color:" + bg);
  return css.join(";");
}

// 1 行の中の &color(..){..} / &size(..){..} を探す（入れ子も）。見つけたら emit(開き, 中身の始め, 閉じ, 種類, 引数)
export function scanSpans(text, emit) {
  const stack = [];
  let i = 0;
  while (i < text.length) {
    OPEN.lastIndex = i;
    const m = OPEN.exec(text);
    const close = text.indexOf("}", i);
    if (m && (close < 0 || m.index < close)) {
      stack.push({ start: m.index, inner: m.index + m[0].length, kind: m[1], args: m[2] });
      i = m.index + m[0].length;
    } else if (close >= 0) {
      const o = stack.pop();
      if (o) emit(o.start, o.inner, close, o.kind, o.args);
      i = close + 1;
    } else break;
  }
}

export function inCode(tree, pos) {
  for (let n = tree.resolveInner(pos, 1); n; n = n.parent) {
    if (n.name === "InlineCode" || n.name === "FencedCode" || n.name === "CodeBlock") return true;
  }
  return false;
}

// [a, b] から marks（{from, to}）を除いた残り
function subtract(a, b, marks) {
  const out = [];
  for (const m of [...marks].sort((x, y) => x.from - y.from)) {
    if (m.to <= a || m.from >= b) continue;
    if (m.from > a) out.push([a, m.from]);
    a = Math.max(a, m.to);
  }
  if (a < b) out.push([a, b]);
  return out;
}

const marksOf = (spans) => spans.flatMap((s) => [{ from: s.from, to: s.innerFrom }, { from: s.innerTo, to: s.to }]);

// from〜to の行にある、記号を隠してよい書式。中身が空、色や大きさがまちがい、組が食い違うものは入れない（記号を見せて直せるように）
export function hiddenSpans(state, from, to) {
  const a = state.doc.lineAt(Math.max(0, from)).from, b = state.doc.lineAt(Math.min(to, state.doc.length)).to;
  const tree = ensureSyntaxTree(state, b, 50) || syntaxTree(state);
  let found = [];
  const links = []; // リンクはひとかたまりの絵にするので、中の書式は数えない
  for (let pos = a; pos <= b;) {
    const line = state.doc.lineAt(pos), base = line.from;
    if (!DIRECTIVE.test(line.text) && !COMMENT.test(line.text)) {
      for (const l of findLinks(line.text)) if (!inCode(tree, base + l.from)) links.push([base + l.from, base + l.to]);
      scanSpans(line.text, (start, inner, close, kind, args) => {
        if (close > inner && spanCss(kind, args) && !inCode(tree, base + start)) {
          found.push({ kind, args, from: base + start, innerFrom: base + inner, innerTo: base + close, to: base + close + 1 });
        }
      });
    }
    pos = line.to + 1;
  }
  tree.iterate({
    from: a, to: b,
    enter(n) {
      const kind = MD[n.name];
      if (!kind) return;
      const open = n.node.firstChild, close = n.node.lastChild;
      if (!open || !close || open.from === close.from || open.from !== n.from || close.to !== n.to) return;
      if (COMMENT.test(state.doc.lineAt(n.from).text)) return;
      found.push({ kind, args: "", from: n.from, innerFrom: open.to, innerTo: close.from, to: n.to });
    },
  });
  found = found.filter((s) => !links.some(([x, y]) => s.from < y && s.to > x && !(s.innerFrom <= x && y <= s.innerTo)));
  const apart = (x, y) => x.to <= y.from || y.to <= x.from || (x.from >= y.innerFrom && x.to <= y.innerTo) || (y.from >= x.innerFrom && y.to <= x.innerTo);
  found = found.filter((x) => found.every((y) => x === y || apart(x, y)));
  const marks = marksOf(found);
  return found.filter((s) => subtract(s.innerFrom, s.innerTo, marks).length).sort((x, y) => x.from - y.from || y.to - x.to);
}

// 書式の端にいるとき、その外側の位置
function outward(p, spans) {
  for (let again = true; again;) {
    again = false;
    for (const s of spans) {
      if (p >= s.innerTo && p < s.to) { p = s.to; again = true; }
      else if (p > s.from && p <= s.innerFrom) { p = s.from; again = true; }
    }
  }
  return p;
}

// 記号の途中にいるとき、その記号の後ろ
function snap(p, marks) {
  const m = marks.find((x) => p > x.from && p < x.to);
  return m ? m.to : p;
}

// p から、見えている 1 文字ぶん進んだ（戻った）位置
function step(state, p, dir, marks) {
  for (let again = true; again;) {
    again = false;
    for (const m of marks) {
      if (dir > 0 && p >= m.from && p < m.to) { p = m.to; again = true; }
      if (dir < 0 && p > m.from && p <= m.to) { p = m.from; again = true; }
    }
  }
  const line = state.doc.lineAt(p), i = p - line.from;
  if (dir > 0 ? p === line.to : p === line.from) return [p, Math.max(0, Math.min(state.doc.length, p + dir))];
  let m;
  for (const l of findLinks(line.text)) {
    if (dir > 0 && l.from === i) return [p, line.from + l.to];
    if (dir < 0 && l.to === i) return [p, line.from + l.from];
  }
  PICTURE.lastIndex = 0;
  while ((m = PICTURE.exec(line.text))) {
    if (dir > 0 && m.index === i) return [p, p + m[0].length];
    if (dir < 0 && m.index + m[0].length === i) return [p, p - m[0].length];
  }
  return [p, line.from + findClusterBreak(line.text, i, dir > 0)];
}

const near = (state, a, b) => hiddenSpans(state, Math.max(0, a - 1), Math.min(state.doc.length, b + 1));

function fixSelection(tr) {
  const { startState: state } = tr;
  const old = state.selection.ranges, sel = tr.newSelection;
  const pointer = tr.isUserEvent("select.pointer");
  let changed = false;
  const ranges = sel.ranges.map((r, i) => {
    const was = old.length === sel.ranges.length ? old[i].head : r.head;
    const spans = near(state, Math.min(was, r.head), Math.max(was, r.head));
    if (!spans.length) return r;
    const marks = marksOf(spans), dir = Math.sign(r.head - was);
    let head = r.empty ? outward(r.head, spans) : snap(r.head, marks);
    const anchor = r.empty ? head : snap(r.anchor, marksOf(near(state, r.anchor, r.anchor)));
    // 見えない記号の上だけを動いたときは、見えている 1 文字ぶん動かす
    if (!pointer && dir && (r.empty ? head === was : !subtract(Math.min(was, head), Math.max(was, head), marks).length)) {
      head = step(state, was, dir, marks)[1];
      if (r.empty) head = outward(head, near(state, head, head));
    }
    if (head === r.head && (r.empty || anchor === r.anchor)) return r;
    changed = true;
    return r.empty ? EditorSelection.cursor(head, r.assoc, r.bidiLevel == null ? undefined : r.bidiLevel, r.goalColumn) : EditorSelection.range(anchor, head, r.goalColumn);
  });
  return changed ? [tr, { selection: EditorSelection.create(ranges, sel.mainIndex), sequential: true }] : tr;
}

function fixChanges(tr) {
  const state = tr.startState, main = state.selection.main;
  const changes = [];
  let altered = false, count = 0, at = 0, added = 0;
  tr.changes.iterChanges((a, b, _c, _d, text) => {
    count++;
    let ins = text.toString(), spans = near(state, a, b), marks = marksOf(spans);
    const plain = () => { changes.push({ from: a, to: b, insert: ins }); at = a; added = ins.length; };
    if (!spans.length) return plain();
    // Backspace / Delete が見えない記号だけに当たったときは、隣の見えている文字を消す
    if (tr.isUserEvent("delete") && a < b && !ins && main.empty && !subtract(a, b, marks).length) {
      const dir = b <= main.head ? -1 : 1;
      const [p, q] = step(state, main.head, dir, marks);
      a = Math.min(p, q); b = Math.max(p, q);
      altered = true;
      spans = near(state, a, b); marks = marksOf(spans);
    }
    let pieces = [], p = a, kept = spans;
    if (a < b) {
      const gone = spans.filter((s) => subtract(s.innerFrom, s.innerTo, marks).every(([x, y]) => x >= a && y <= b)
        && !(ins && a >= s.from && b <= s.to));
      kept = spans.filter((s) => !gone.includes(s));
      pieces = subtract(a, b, marksOf(kept));
      if (pieces.length) p = pieces[0][0];
      for (const m of marksOf(gone)) if (m.from < a || m.to > b) pieces.push([m.from, m.to]);
    }
    if (!pieces.length) p = snap(p, marksOf(kept));
    if (ins.includes("\n")) {
      if (a === b) p = outward(p, kept);
      const end = Math.max(p, a < b ? b : p);
      const around = kept.filter((s) => s.innerFrom < p && end < s.innerTo);
      if (around.length) {
        // 書式の途中で改行：前の行でいったん閉じて、次の行で開き直す
        const open = around.map((s) => state.sliceDoc(s.from, s.innerFrom)).join("");
        const close = around.map((s) => state.sliceDoc(s.innerTo, s.to)).reverse().join("");
        const lines = ins.split("\n");
        ins = lines.map((l, i) => {
          if (i === 0) return l + close;
          if (i < lines.length - 1) return l.trim() ? open + l + close : l;
          const lead = /^\s*/.exec(l)[0];
          return lead + open + l.slice(lead.length);
        }).join("\n");
        // ** などは、すぐ内側に空白があると効かない
        const low = Math.max(...around.map((s) => s.innerFrom)), high = Math.min(...around.map((s) => s.innerTo));
        let x = p, y = end;
        while (x > low + 1 && /[ \t]/.test(state.sliceDoc(x - 1, x))) x--;
        while (y < high - 1 && /[ \t]/.test(state.sliceDoc(y, y + 1))) y++;
        if (x < p) pieces.push([x, p]);
        if (y > end) pieces.push([end, y]);
      }
    }
    pieces.sort((x, y) => x[0] - y[0]);
    const merged = [];
    for (const [x, y] of pieces) {
      const last = merged[merged.length - 1];
      if (last && x <= last[1]) last[1] = Math.max(last[1], y); else merged.push([x, y]);
    }
    const target = merged.find(([x, y]) => x <= p && p <= y);
    if (target) p = target[0];
    if (merged.length === (a < b ? 1 : 0) && p === a && (!target || target[1] === b) && ins === text.toString()) return plain();
    altered = true;
    if (!target && ins) changes.push({ from: p, insert: ins });
    for (const [x, y] of merged) changes.push({ from: x, to: y, insert: target && x === target[0] ? ins : "" });
    at = p; added = ins.length;
  });
  if (!altered) return tr;
  const set = state.changes(changes);
  const spec = { changes: set, effects: tr.effects, scrollIntoView: tr.scrollIntoView, annotations: Transaction.userEvent.of(tr.annotation(Transaction.userEvent)) };
  if (count === 1) spec.selection = EditorSelection.cursor(set.mapPos(at, -1) + added);
  return spec;
}

export const keepMarks = EditorState.transactionFilter.of((tr) => {
  if (tr.annotation(raw)) return tr;
  if (tr.docChanged) return tr.isUserEvent("input") || tr.isUserEvent("delete") ? fixChanges(tr) : tr;
  return tr.selection && tr.isUserEvent("select") ? fixSelection(tr) : tr;
});

// コピー・切り取り：選んだ範囲からはみ出した書式の記号（片方だけの "}" など）は入れない
export function copyText(text, state) {
  const { ranges } = state.selection;
  if (ranges.length !== 1 || ranges[0].empty) return text;
  const { from, to } = ranges[0];
  const loose = marksOf(hiddenSpans(state, from, to).filter((s) => s.from < from || s.to > to));
  return loose.length ? subtract(from, to, loose).map(([a, b]) => state.sliceDoc(a, b)).join("") : text;
}

// 選んだ範囲の書式を全部外す（はみ出している書式は、選んでいない所だけ残す）。外すものが無ければ null
export function clearFormat(state) {
  const { from, to } = state.selection.main;
  const spans = hiddenSpans(state, from, to), marks = marksOf(spans);
  const seen = subtract(from, to, marks);
  if (!seen.length) return null;
  const s = seen[0][0], e = seen[seen.length - 1][1];
  const remove = [], close = [], open = [];
  for (const x of spans) { // 外側から順
    const a = Math.max(s, x.innerFrom), b = Math.min(e, x.innerTo);
    if (a >= b) continue;
    if (subtract(x.innerFrom, a, marks).length) close.unshift({ from: a, insert: state.sliceDoc(x.innerTo, x.to) });
    else remove.push({ from: x.from, to: x.innerFrom });
    if (subtract(b, x.innerTo, marks).length) open.push({ from: b, insert: state.sliceDoc(x.from, x.innerFrom) });
    else remove.push({ from: x.innerTo, to: x.to });
  }
  if (!remove.length && !close.length && !open.length) return null;
  const changes = state.changes([...close, ...open, ...remove]);
  const anchor = changes.mapPos(s, 1);
  return { changes, selection: { anchor, head: Math.max(anchor, changes.mapPos(e, -1)) } };
}

// 書式を付ける・変える・外す。kind は color / size / strong / em / del。
// value は色や大きさ（null なら外す）。strong / em / del は value を渡さず、付いていれば外す。
export function format(state, kind, value, sample) {
  const { from: s0, to: e0 } = state.selection.main;
  const spans = hiddenSpans(state, s0, e0), marks = marksOf(spans);
  const toggle = kind in MARKS;
  const openText = (args) => (toggle ? MARKS[kind] : "&" + kind + "(" + args + "){");
  const closeText = toggle ? MARKS[kind] : "}";
  // 文字の色だけを変えるときは、背景色を残す
  const reopen = (s) => {
    const comma = kind === "color" ? s.args.indexOf(",") : -1;
    return openText(comma >= 0 ? value + s.args.slice(comma) : value);
  };
  const same = spans.filter((s) => s.kind === kind);
  const drop = (s) => [{ from: s.from, to: s.innerFrom }, { from: s.innerTo, to: s.to }];
  const done = (changes, a, b) => {
    const set = state.changes(changes);
    const x = set.mapPos(a, a === b ? -1 : 1);
    return { changes: set, selection: { anchor: x, head: a === b ? x : Math.max(x, set.mapPos(b, -1)) } };
  };

  if (s0 === e0) {
    const hit = same.filter((s) => s.from <= s0 && s0 <= s.to).pop(); // いちばん内側
    if (hit) return done(toggle || value === null ? drop(hit) : [{ from: hit.from, to: hit.innerFrom, insert: reopen(hit) }], s0, s0);
    if (value === null) return null;
    const head = openText(value);
    return { changes: { from: s0, insert: head + sample + closeText }, selection: { anchor: s0 + head.length, head: s0 + head.length + sample.length } };
  }

  // 選んだ範囲のうち、見えている文字
  const seen = subtract(s0, e0, marks);
  if (!seen.length) return null;
  const s = seen[0][0], e = seen[seen.length - 1][1];
  const covered = (x) => subtract(x.innerFrom, x.innerTo, marks).every(([a, b]) => a >= s && b <= e);

  const exact = same.filter((x) => covered(x) && x.innerFrom <= s && e <= x.innerTo).pop();
  if (exact && !toggle && value !== null) return done([{ from: exact.from, to: exact.innerFrom, insert: reopen(exact) }], s, e);

  // 書式を付ける所：行と、はみ出した書式の境目で分ける
  const crossing = marksOf(spans.filter((x) => !covered(x)));
  let parts = [];
  for (let pos = s; pos <= e;) {
    const line = state.doc.lineAt(pos);
    let a = Math.max(s, line.from);
    const b = Math.min(e, line.to);
    if (a === line.from) a += LINE_PREFIX.exec(line.text)[0].length;
    if (!/^\s*\|/.test(line.text) && !DIRECTIVE.test(line.text) && !COMMENT.test(line.text)) parts.push(...subtract(a, b, crossing));
    pos = line.to + 1;
  }
  if (toggle) {
    parts = parts.map(([a, b]) => {
      while (a < b && /\s/.test(state.sliceDoc(a, a + 1))) a++;
      while (a < b && /\s/.test(state.sliceDoc(b - 1, b))) b--;
      return [a, b];
    });
  }
  parts = parts.filter(([a, b]) => a < b && subtract(a, b, marks).length);
  const has = ([a, b]) => subtract(a, b, marks).every(([x, y]) => !state.sliceDoc(x, y).trim() || same.some((t) => t.innerFrom <= x && y <= t.innerTo));

  if (value === null || (toggle && parts.length && parts.every(has))) {
    const changes = [];
    for (const x of same) {
      const a = Math.max(s, x.innerFrom), b = Math.min(e, x.innerTo);
      if (a >= b) continue;
      const left = subtract(x.innerFrom, a, marks).length > 0, right = subtract(b, x.innerTo, marks).length > 0;
      // 中の別の書式をまたぐときは、分けられないので全部外す
      const cross = spans.some((y) => y !== x && y.from >= x.innerFrom && y.to <= x.innerTo && ((left && y.from < a && a < y.to) || (right && y.from < b && b < y.to)));
      if (cross) { changes.push(...drop(x)); continue; }
      if (left) changes.push({ from: a, insert: closeText }); else changes.push(drop(x)[0]);
      if (right) changes.push({ from: b, insert: state.sliceDoc(x.from, x.innerFrom) }); else changes.push(drop(x)[1]);
    }
    return changes.length ? done(changes, s, e) : null;
  }

  const changes = [];
  for (const part of parts) {
    if (toggle && has(part)) continue;
    let [a, b] = part;
    // 丸ごと入っている書式は、その外側から囲む
    for (const x of spans) if (covered(x) && x.innerFrom < b && x.innerTo > a) { a = Math.min(a, x.from); b = Math.max(b, x.to); }
    changes.push({ from: a, insert: openText(value) });
    for (const x of same) if (covered(x) && x.from >= a && x.to <= b) changes.push(...drop(x));
    changes.push({ from: b, insert: closeText });
  }
  return changes.length ? done(changes, s, e) : null;
}
