// Formatted text for an interface that draws and does not parse.
import { marked, type Token, type Tokens } from "marked";
import type { Block, Span } from "./contract.ts";

type Style = NonNullable<Span["style"]>[number];

export function toBlocks(markdown: string): Block[] {
  return blocks(marked.lexer(markdown, { gfm: true }));
}

function blocks(tokens: Token[]): Block[] {
  return tokens.flatMap((token): Block[] => {
    switch (token.type) {
      case "space":
      case "def":
      case "checkbox":
        return [];
      case "heading":
        return [{ type: "heading", level: token.depth, spans: spans(token.tokens ?? []) }];
      case "code":
        return [{ type: "code", language: (token.lang ?? "").split(/\s/)[0], text: token.text }];
      case "blockquote":
        return [{ type: "quote", blocks: blocks(token.tokens ?? []) }];
      case "hr":
        return [{ type: "rule" }];
      case "list": {
        const list = token as Tokens.List;
        const items = list.items.map((item) => ({ ...(item.task ? { checked: item.checked === true } : {}), blocks: blocks(item.tokens) }));
        return [{ type: "list", ordered: list.ordered, start: Number(list.start) || (list.ordered ? 0 : 1), items }];
      }
      case "table": {
        const table = token as Tokens.Table;
        const cells = (row: Tokens.TableCell[]) => row.map((cell) => spans(cell.tokens));
        return [{ type: "table", align: table.align, head: cells(table.header), rows: table.rows.map(cells) }];
      }
      default: {
        // Paragraphs, the text of a list item, and HTML, which is shown as it was written.
        const text = "tokens" in token && token.tokens ? spans(token.tokens) : spans([{ type: "html", raw: token.raw, text: token.raw } as Token]);
        return text.length > 0 ? [{ type: "text", spans: text }] : [];
      }
    }
  });
}

function spans(tokens: Token[], style: Style[] = [], link?: string): Span[] {
  const result: Span[] = [];
  const add = (span: Span) => {
    const last = result.at(-1);
    if (!span.text) return;
    if (last && last.link === span.link && String(last.style ?? "") === String(span.style ?? "")) last.text += span.text;
    else result.push(span);
  };
  const plain = (text: string, extra: Style[] = []) => {
    const all = [...new Set([...style, ...extra])];
    add({ text, ...(all.length > 0 ? { style: all } : {}), ...(link ? { link } : {}) });
  };
  const inside = (token: Token, extra: Style[], to = link) => {
    for (const span of spans(("tokens" in token && token.tokens) || [], [...style, ...extra], to)) add(span);
  };
  for (const token of tokens) {
    if (token.type === "strong") inside(token, ["bold"]);
    else if (token.type === "em") inside(token, ["italic"]);
    else if (token.type === "del") inside(token, ["strike"]);
    else if (token.type === "link") inside(token, [], safeLink(token.href) ?? link);
    else if (token.type === "codespan") plain(token.text, ["code"]);
    else if (token.type === "br") plain("\n");
    else if (token.type === "checkbox") continue;
    else if (token.type === "image") {
      const to = safeLink(token.href);
      add({ text: token.text || token.href, ...(to ? { link: to } : {}) });
    } else if ("tokens" in token && token.tokens) inside(token, []);
    else if (token.type === "text") plain(unescape(token.text));
    else plain("text" in token ? token.text : token.raw);
  }
  return result;
}

function safeLink(href: string): string | undefined {
  return /^(https?:\/\/|mailto:)/i.test(href) ? href : undefined;
}

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: "\u00a0" };

function unescape(text: string): string {
  return text.replace(/&(?:#(\d{1,7})|#x([\da-f]{1,6})|([a-z]+));/gi, (all, decimal, hex, name) => {
    if (name) return ENTITIES[name.toLowerCase()] ?? all;
    const code = decimal ? Number(decimal) : Number.parseInt(hex, 16);
    return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : all;
  });
}

/** What a voice reads: no code blocks, signs or addresses. */
export function toSpeech(list: Block[]): string {
  const line = (all: Span[]) =>
    all
      .map((s) => s.text)
      .join("")
      .replace(/https?:\/\/\S+/g, "link")
      .trim();
  const ended = (text: string) => (!text || /[.!?:;,]$/.test(text) ? text : `${text}.`);
  return list
    .map((block) => {
      if (block.type === "text" || block.type === "heading") return ended(line(block.spans));
      if (block.type === "quote") return toSpeech(block.blocks);
      if (block.type === "list") return block.items.map((item) => toSpeech(item.blocks)).join("\n");
      if (block.type === "table") return block.rows.map((row) => ended(row.map(line).filter(Boolean).join(", "))).join("\n");
      return "";
    })
    .filter(Boolean)
    .join("\n");
}
