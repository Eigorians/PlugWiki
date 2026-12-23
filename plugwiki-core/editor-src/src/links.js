// リンクの読み書き（画面は使わない）。[[ページ]] / [[文字>ページ]] / [文字](URL)
const WIKI = /\[\[([^\[\]\n]+)\]\]/g;
const MD = /\[([^\[\]\n]*)\]\(\s*<?((?:[^()\s<>]|\([^()\s]*\))+)>?(\s+"[^"\n]*")?\s*\)/g;

export const isUrl = (s) => /^(https?:\/\/|mailto:)/i.test(s);
// ページの名前ではなく、[文字](..) で書く行き先（/list や #見出し も）
const isAddress = (s) => isUrl(s) || /^[/#]/.test(s);

// 1 行の中のリンク（画像は除く）→ [{ from, to, markup, label, target, title }]
export function findLinks(text) {
  const out = [];
  let m;
  WIKI.lastIndex = MD.lastIndex = 0;
  while ((m = WIKI.exec(text))) {
    const i = m[1].lastIndexOf(">"); // サーバー（WikiLinkPostProcessor）と同じ
    const label = (i >= 0 ? m[1].slice(0, i) : m[1]).trim(), target = (i >= 0 ? m[1].slice(i + 1) : m[1]).trim();
    if (target) out.push({ from: m.index, to: m.index + m[0].length, markup: m[0], label: label || target, target, title: "" });
  }
  while ((m = MD.exec(text))) {
    if (text[m.index - 1] === "!" || text[m.index - 1] === "\\") continue;
    const from = m.index, to = from + m[0].length;
    if (out.some((l) => from < l.to && to > l.from)) continue;
    out.push({ from, to, markup: m[0], label: m[1] || m[2], target: m[2], title: m[3] || "" });
  }
  return out.sort((a, b) => a.from - b.from);
}

export function linkText(label, target, title) {
  target = target.trim();
  label = label.replace(/[\[\]\n]/g, " ").trim();
  if (isAddress(target)) {
    const url = target.replace(/\s/g, "%20").replace(/[()<>]/g, (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase());
    return "[" + (label || target.replace(/[\[\]]/g, "")) + "](" + url + (title || "") + ")";
  }
  target = target.replace(/[\[\]<>\n]/g, "").trim();
  label = label.replace(/>/g, "＞");
  return !label || label === target ? "[[" + target + "]]" : "[[" + label + ">" + target + "]]";
}

// 「開く」で開く住所
export function linkHref(target) {
  if (isAddress(target)) return target;
  return "/pages/" + target.split("/").map(encodeURIComponent).join("/");
}
