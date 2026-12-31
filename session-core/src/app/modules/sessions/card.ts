// The card of a new agent, as the phone shows it: our own lines, written out in the same way, against those of the hub.
import type { AgentForm, COMPARED } from "./sources-contract.ts";

/** Characters that cannot be seen or that turn the reading order, written out as the bridge does. */
const visible = (text: string) =>
  text.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\p{Co}\p{Cs}\u115f\u1160\u3164\uffa0]|(?! )\p{Zs}/gu, (c) => (c === "\t" ? "\t" : `\\u{${c.codePointAt(0)!.toString(16)}}`));
const quoted = (text: string) => text.split(/\r\n|\n/).map((line) => `| ${visible(line)}`);

const MESSAGE = "First message (";
/** The known lines in their order. */
const STARTS = ["Create an agent on ", "Asked by: ", "Title: ", "Provider: ", "Model: ", "Mode: ", "Directory: ", "Folder: ", "Labels: ", "Workspace: ", "Answer until: ", "Request: ", MESSAGE];

export interface Compared {
  result: keyof typeof COMPARED;
  /** Of the card, when only it differs. */
  directory: string | null;
}
const CHANGED: Compared = { result: "changed", directory: null };

/** `source`: the id of this page or app. Lines that are not known here are shown to the user, and not judged. */
export function compareCard(card: string, form: AgentForm, source: string, request: string): Compared {
  const lines = card.split("\n");
  // The bridge writes these out, so one that is there was not written by it.
  if (lines.some((line) => visible(line) !== line)) return CHANGED;
  const at = lines.findIndex((line) => line.startsWith(MESSAGE));
  const message = quoted(form.message);
  // Nothing may follow the message or stand between its lines.
  if (at < 0 || lines.length !== at + 1 + message.length || message.some((line, i) => line !== lines[at + 1 + i])) return CHANGED;
  const known = lines.slice(0, at + 1).flatMap((line) => {
    const i = STARTS.findIndex((start) => line.startsWith(start));
    return i < 0 ? [] : [{ i, text: line.slice(STARTS[i]!.length) }];
  });
  if (known.length !== STARTS.length || known.some(({ i }, place) => i !== place)) return CHANGED;
  // What looks like a line of the message belongs to it.
  if (lines.slice(0, at).some((line) => line.startsWith("|"))) return CHANGED;
  const [computer, by, title, provider, model, mode, directory, folder, labels, , , id, count] = known.map(({ text }) => text) as [string, ...string[]];
  const good = [
    computer.endsWith(` (${visible(form.server)})`),
    by!.endsWith(` (${source})`),
    title === visible(form.title),
    provider === visible(form.provider),
    model === visible(form.model),
    mode === visible(form.mode),
    form.folder === null ? folder === "none" : folder!.endsWith(` (${visible(form.folder)})`),
    labels === (form.labels.map(visible).join(", ") || "none"),
    id!.startsWith(`${request} `) && /^\S+$/.test(id!.slice(request.length + 1)),
    count === `${form.message.length} characters):`,
  ];
  if (!good.every(Boolean)) return CHANGED;
  return directory === visible(form.directory) ? { result: "same", directory: null } : { result: "directory", directory: directory! };
}
