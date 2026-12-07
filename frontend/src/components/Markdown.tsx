import { Fragment, type ReactNode } from "react";

/**
 * Small, dependency-free Markdown renderer for chat replies. It builds React elements only (no innerHTML), so model
 * output can never inject HTML or scripts. Supports headings, paragraphs, bold/italic/strikethrough, inline code,
 * fenced code blocks, ordered/unordered lists, block quotes, tables, horizontal rules and http(s) links.
 */
export default function Markdown({ text }: { text: string }) {
  return <div className="md">{blocks(text.replace(/\r\n?/g, "\n"))}</div>;
}

function blocks(src: string): ReactNode[] {
  const lines = src.split("\n");
  const out: ReactNode[] = [];
  let i = 0;
  let key = 0;
  const isTableSep = (l: string) => /^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?\s*$/.test(l);
  const startsBlock = (l: string) => /^(#{1,6}\s|```|~~~|>\s?|\s*([-*+]|\d+[.)])\s+|\s*(-{3,}|\*{3,}|_{3,})\s*$)/.test(l);

  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) { i++; continue; }

    const fence = line.match(/^(```|~~~)\s*([\w+#.-]*)/);
    if (fence) {
      const body: string[] = [];
      i++;
      while (i < lines.length && !lines[i].startsWith(fence[1])) body.push(lines[i++]);
      i++; // closing fence (or end of text while a reply is still being written)
      out.push(<pre key={key++} className="md-code">{fence[2] && <span className="md-lang">{fence[2]}</span>}<code>{body.join("\n")}</code></pre>);
      continue;
    }
    const h = line.match(/^(#{1,6})\s+(.*)$/);
    if (h) {
      const Tag = `h${Math.min(h[1].length + 2, 6)}` as "h3";
      out.push(<Tag key={key++}>{inline(h[2])}</Tag>);
      i++;
      continue;
    }
    if (/^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(line)) { out.push(<hr key={key++} />); i++; continue; }
    if (/^>\s?/.test(line)) {
      const body: string[] = [];
      while (i < lines.length && /^>\s?/.test(lines[i])) body.push(lines[i++].replace(/^>\s?/, ""));
      out.push(<blockquote key={key++}>{blocks(body.join("\n"))}</blockquote>);
      continue;
    }
    if (line.includes("|") && i + 1 < lines.length && isTableSep(lines[i + 1])) {
      const cells = (l: string) => l.trim().replace(/^\|/, "").replace(/\|$/, "").split("|").map((c) => c.trim());
      const head = cells(line);
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && lines[i].includes("|") && lines[i].trim()) rows.push(cells(lines[i++]));
      out.push(
        <div key={key++} className="md-table"><table>
          <thead><tr>{head.map((c, j) => <th key={j}>{inline(c)}</th>)}</tr></thead>
          <tbody>{rows.map((r, ri) => <tr key={ri}>{head.map((_, j) => <td key={j}>{inline(r[j] ?? "")}</td>)}</tr>)}</tbody>
        </table></div>,
      );
      continue;
    }
    const li = line.match(/^(\s*)([-*+]|\d+[.)])\s+(.*)$/);
    if (li) {
      const ordered = /\d/.test(li[2]);
      const indent = li[1].length;
      const items: string[][] = [];
      while (i < lines.length) {
        const m = lines[i].match(/^(\s*)([-*+]|\d+[.)])\s+(.*)$/);
        if (m && m[1].length <= indent && /\d/.test(m[2]) === ordered) { items.push([m[3]]); i++; continue; }
        // nested list lines and wrapped continuation lines belong to the current item
        if (items.length && lines[i].trim() && (/^\s+/.test(lines[i]) || !startsBlock(lines[i]))) {
          items[items.length - 1].push(lines[i].replace(new RegExp(`^\\s{0,${indent + 4}}`), ""));
          i++;
          continue;
        }
        break;
      }
      const start = ordered ? parseInt(li[2], 10) : undefined;
      const children = items.map((it, j) => {
        const [first, ...rest] = it;
        return <li key={j}>{inline(first)}{rest.length > 0 && blocks(rest.join("\n"))}</li>;
      });
      out.push(ordered ? <ol key={key++} start={start}>{children}</ol> : <ul key={key++}>{children}</ul>);
      continue;
    }
    const para: string[] = [];
    while (i < lines.length && lines[i].trim() && !(para.length && startsBlock(lines[i]))) para.push(lines[i++]);
    out.push(<p key={key++}>{para.map((l, j) => <Fragment key={j}>{j > 0 && <br />}{inline(l)}</Fragment>)}</p>);
  }
  return out;
}

const INLINE = /(`+)([\s\S]*?)\1|\*\*([^*]+)\*\*|__([^_]+)__|~~([^~]+)~~|\*([^*\s][^*]*)\*|(?<![\w])_([^_\s][^_]*)_(?![\w])|\[([^\]]+)\]\(([^)\s]+)\)|(https?:\/\/[^\s<>()]+[^\s<>().,;:!?'"])/;

function inline(text: string): ReactNode[] {
  const out: ReactNode[] = [];
  let rest = text;
  let key = 0;
  while (rest) {
    const m = rest.match(INLINE);
    if (!m || m.index === undefined) { out.push(rest); break; }
    if (m.index > 0) out.push(rest.slice(0, m.index));
    if (m[1]) out.push(<code key={key++}>{m[2]}</code>);
    else if (m[3] || m[4]) out.push(<strong key={key++}>{inline(m[3] ?? m[4])}</strong>);
    else if (m[5]) out.push(<del key={key++}>{inline(m[5])}</del>);
    else if (m[6] || m[7]) out.push(<em key={key++}>{inline(m[6] ?? m[7])}</em>);
    else if (m[8]) out.push(safeLink(m[9], inline(m[8]), key++));
    else if (m[10]) out.push(safeLink(m[10], m[10], key++));
    rest = rest.slice(m.index + m[0].length);
  }
  return out;
}

function safeLink(href: string, label: ReactNode, key: number) {
  // only web links are clickable; javascript:, data: and the like stay plain text
  if (!/^https?:\/\//i.test(href)) return <Fragment key={key}>{label}</Fragment>;
  return <a key={key} href={href} target="_blank" rel="noreferrer noopener">{label}</a>;
}
