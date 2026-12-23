// npm test で走らせる。| がカーソル、[ ] が選んだ範囲
import test from "node:test";
import assert from "node:assert/strict";
import { EditorState, EditorSelection } from "@codemirror/state";
import { Language, defineLanguageFacet } from "@codemirror/language";
import { parser, GFM } from "@lezer/markdown";
import { keepMarks, format, clearFormat, copyText, hiddenSpans, raw } from "../src/inline.js";

import { findLinks, linkText, linkHref } from "../src/links.js";

const md = new Language(defineLanguageFacet(), parser.configure(GFM), [], "markdown");
const A = "‹", B = "›", C = "¦";
function make(t) {
  let anchor, head;
  if (t.includes(C)) { anchor = head = t.indexOf(C); t = t.replace(C, ""); }
  else { anchor = t.indexOf(A); t = t.replace(A, ""); head = t.indexOf(B); t = t.replace(B, ""); }
  return EditorState.create({ doc: t, selection: { anchor, head }, extensions: [md, keepMarks] });
}
function show(s) {
  const t = s.doc.toString(), { from, to } = s.selection.main;
  return from === to ? t.slice(0, from) + C + t.slice(from) : t.slice(0, from) + A + t.slice(from, to) + B + t.slice(to);
}
const eq = (s, want) => assert.equal(show(s), want);
const type = (s, x, ev = "input.type") => { const r = s.selection.main; return s.update({ changes: { from: r.from, to: r.to, insert: x }, selection: { anchor: r.from + x.length }, userEvent: ev }).state; };
const back = (s) => { const r = s.selection.main; return s.update(r.empty ? { changes: { from: r.from - 1, to: r.from }, userEvent: "delete.backward" } : { changes: { from: r.from, to: r.to }, userEvent: "delete.selection" }).state; };
const del = (s) => { const r = s.selection.main; return s.update({ changes: { from: r.from, to: r.from + 1 }, userEvent: "delete.forward" }).state; };
const go = (s, d) => { const h = s.selection.main.head; return s.update({ selection: { anchor: h + d }, userEvent: "select" }).state; };
const fmt = (s, ...a) => { const r = format(s, ...a); return r ? s.update({ ...r, annotations: raw.of(true), userEvent: "input" }).state : s; };

test("矢印は記号を飛ばす", () => {
  let s = make("a¦&color(red){xy}b");
  eq((s = go(s, 1)), "a&color(red){x¦y}b");
  eq((s = go(s, 1)), "a&color(red){xy}¦b");
  eq((s = go(s, 1)), "a&color(red){xy}b¦");
  eq((s = go(s, -1)), "a&color(red){xy}¦b");
  eq((s = go(s, -1)), "a&color(red){x¦y}b");
  eq((s = go(s, -1)), "a¦&color(red){xy}b");
  eq(go(s, -1), "¦a&color(red){xy}b");
});
test("重なった書式・隣り合う書式でも止まらない", () => {
  let s = make("¦&color(red){&size(20){x}}**y**z");
  const seen = [];
  for (let i = 0; i < 3; i++) { s = go(s, 1); seen.push(s.selection.main.head); }
  assert.deepEqual(seen, [25, 30, 31]);
  eq(s, "&color(red){&size(20){x}}**y**z¦");
});
test("端で書くと、ふつうの文字", () => {
  let s = make("¦&color(red){x}");
  s = s.update({ selection: { anchor: 13 }, userEvent: "select.pointer" }).state;
  eq(type(s, "b"), "&color(red){x}b¦");
});
test("中で書き続けると、同じ書式のまま", () => {
  let s = type(make("&color(red){‹文字›}"), "あ");
  eq(s, "&color(red){あ¦}");
  eq(type(s, "い"), "&color(red){あい¦}");
  eq(go(s, 1), "&color(red){あ}¦");
});
test("Backspace / Delete は見える文字だけを消す", () => {
  eq(back(make("&color(red){xy}¦")), "&color(red){x¦}");
  eq(back(make("a&color(red){¦xy}")), "¦&color(red){xy}");
  eq(del(make("¦&color(red){xy}")), "&color(red){¦y}");
  eq(del(make("&color(red){xy¦}b")), "&color(red){xy}¦");
  eq(back(make("**xy**¦")), "**x¦**");
});
test("中が空になったら記号も消す", () => {
  eq(back(make("a&color(red){x¦}b")), "a¦b");
  eq(back(make("a&color(red){&size(20){x}}¦b")), "a¦b");
  eq(back(make("a~~‹xy›~~b")), "a¦b");
  eq(back(make("a**x**¦")), "a¦");
});
test("はみ出して消しても組が崩れない", () => {
  eq(back(make("&color(red){x‹y}b›c")), "&color(red){x¦}c");
  eq(back(make("a‹b&color(red){x›y}")), "a¦&color(red){y}");
  eq(type(make("a‹b&color(red){x›y}"), "Q"), "aQ¦&color(red){y}");
  eq(type(make("‹a&color(red){x}b›"), "Q"), "Q¦");
  eq(type(make("a‹&color(red){x}›b"), "Q"), "a&color(red){Q¦}b");
});
test("途中で改行すると、両方の行に書式が残る", () => {
  eq(type(make("&color(red){x¦y}"), "\n", "input"), "&color(red){x}\n&color(red){¦y}");
  eq(type(make("**foo ¦bar**"), "\n", "input"), "**foo**\n**¦bar**");
  eq(type(make("&color(red){xy¦}"), "\n", "input"), "&color(red){xy}\n¦");
});
test("コード・まちがった色・空・コメントは隠さない", () => {
  for (const t of ["`&color(red){x}`", "&color(1){x}", "&size(999){x}", "&color(red){}", "// **x**", "#part(&color(red){x})"]) {
    assert.equal(hiddenSpans(make("¦" + t), 0, t.length).length, 0, t);
  }
});
test("コピーに片方だけの記号を入れない", () => {
  const c = (t) => { const s = make(t), r = s.selection.main; return copyText(s.sliceDoc(r.from, r.to), s); };
  assert.equal(c("&color(red){x‹y}b›"), "yb");
  assert.equal(c("‹&color(red){xy}b›"), "&color(red){xy}b");
});
test("重なっていても、色だけ・大きさだけを変える", () => {
  eq(fmt(make("&color(red){&size(20){x¦y}}"), "color", "blue"), "&color(blue){&size(20){x¦y}}");
  eq(fmt(make("&color(red){&size(20){x¦y}}"), "color", null), "&size(20){x¦y}");
  eq(fmt(make("&color(red){&size(20){‹xy›}}"), "size", null), "&color(red){‹xy›}");
  eq(fmt(make("&color(red,yellow){‹xy›}"), "color", "blue"), "&color(blue,yellow){‹xy›}");
});
test("カーソルを置くだけで外せる", () => {
  eq(fmt(make("**太¦字**"), "strong"), "太¦字");
  eq(fmt(make("~~x~~¦"), "del"), "x¦");
});
test("一部だけ付ける・外す", () => {
  eq(fmt(make("**a‹b›c**"), "strong"), "**a**‹b›**c**");
  eq(fmt(make("&color(red){a‹b›c}"), "color", "blue"), "&color(red){a&color(blue){‹b›}c}");
  eq(fmt(make("&color(red){a‹b}c›d"), "size", "20"), "&color(red){a&size(20){‹b}}&size(20){c›}d");
  eq(fmt(make("‹a**b**c›"), "strong"), "**‹abc›**");
  eq(fmt(make("‹a&color(red){b}c›"), "color", "blue"), "&color(blue){‹abc›}");
});
test("何行か選んでも、行ごとに付く", () => {
  eq(fmt(make("‹## a\n- b\n\nc›"), "strong"), "‹## **a**\n- **b**\n\n**c›**");
});
test("選んでいなければ見本を入れる", () => {
  eq(fmt(make("a¦"), "color", "red", "文字"), "a&color(red){‹文字›}");
});
test("でたらめに操作しても、記号だけが残らない", () => {
  let seed = 7; const rnd = (n) => (seed = (seed * 48271) % 2147483647) % n;
  const visible = (s) => { const m = hiddenSpans(s, 0, s.doc.length).flatMap((x) => [[x.from, x.innerFrom], [x.innerTo, x.to]]); return [...s.doc.toString()].filter((_, i) => !m.some(([a, b]) => i >= a && i < b)).join(""); };
  for (let k = 0; k < 3000; k++) {
    let s = make("¦abcdefgh");
    for (let i = 0; i < 8; i++) {
      const n = s.doc.length, a = rnd(n + 1), b = rnd(n + 1), before = s.doc.toString();
      s = s.update({ selection: { anchor: a, head: b }, userEvent: "select.pointer" }).state;
      const op = rnd(6), at = show(s);
      if (op < 2) s = fmt(s, "color", rnd(3) ? "red" : null, "x");
      else if (op === 2) s = fmt(s, "size", rnd(3) ? "20" : null, "x");
      else if (op === 3 && (!s.selection.main.empty || s.selection.main.from > 0)) s = back(s);
      else s = type(s, "z");
      assert.match(visible(s), /^[a-z]*$/, before + " / " + op + " / " + at + " → " + s.doc);
    }
  }
});
test("リンクを読む・書く", () => {
  const one = (t) => { const [l] = findLinks(t); return l && [l.label, l.target]; };
  assert.deepEqual(one("a[[ルール]]b"), ["ルール", "ルール"]);
  assert.deepEqual(one("[[決まり>ルール]]"), ["決まり", "ルール"]);
  assert.deepEqual(one("[[外>https://a.example/?x=1]]"), ["外", "https://a.example/?x=1"]);
  assert.deepEqual(one("[文字](https://a.example/b_(c))"), ["文字", "https://a.example/b_(c)"]);
  assert.equal(one("![絵](/files/a.png)"), undefined);
  assert.equal(linkText("決まり", "ルール"), "[[決まり>ルール]]");
  assert.equal(linkText("", "ルール"), "[[ルール]]");
  assert.equal(linkText("外", "https://a.example/(b) c"), "[外](https://a.example/%28b%29%20c)");
  assert.equal(linkText("a>b[c]", "ルール"), "[[a＞b c>ルール]]");
  for (const [l, t] of [["a", "ルール"], ["a", "https://a.example/"], ["一覧", "/list"], ["x", "x"]]) assert.deepEqual(one(linkText(l, t)), [l, t]);
  assert.equal(linkHref("サッカー/ball"), "/pages/" + encodeURIComponent("サッカー") + "/ball");
});
test("リンクはひとかたまりで消え、書式の中でも組が崩れない", () => {
  eq(back(make("**a[[b>c]]**¦")), "**a¦**");
  eq(back(make("a&color(red){[[b>c]]}¦")), "a¦");
  eq(fmt(make("a‹[[b>c]]›"), "strong"), "a**‹[[b>c]]›**");
  assert.equal(hiddenSpans(make("¦[[**b**>c]]"), 0, 5).length, 0);
});
test("書式をまとめて外す", () => {
  const clear = (t) => { const s = make(t), r = clearFormat(s); return r ? show(s.update({ ...r, annotations: raw.of(true) }).state) : null; };
  assert.equal(clear("‹a&color(red){&size(20){b}}**c**~~d~~›"), "‹abcd›");
  assert.equal(clear("&color(red){&size(20){a‹b›c}}"), "&color(red){&size(20){a}}‹b›&color(red){&size(20){c}}");
  assert.equal(clear("**a‹b**c~~d›e~~"), "**a**‹bcd›~~e~~");
  assert.equal(clear("&color(red){a‹b&size(20){c›d}e}"), "&color(red){a}‹bc›&color(red){&size(20){d}e}");
  assert.equal(clear("‹## a**b**›"), "‹## ab›");
  assert.equal(clear("‹ab›"), null);
});
