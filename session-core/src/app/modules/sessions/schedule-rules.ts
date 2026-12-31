// When a schedule runs, in words.
const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const ORDINAL = ["", "", "second ", "third ", "fourth "];
const and = (list: string[]) => (list.length < 2 ? list.join("") : `${list.slice(0, -1).join(", ")} and ${list.at(-1)}`);
const every = (n: number, unit: string) => (n === 1 ? `Every ${unit}` : `Every ${n} ${unit}s`);

function onDays(days: number[]): string {
  const all = [...new Set(days.map((d) => d % 7))].sort((a, b) => ((a + 6) % 7) - ((b + 6) % 7));
  return all.length === 7 ? "day" : all.join() === "1,2,3,4,5" ? "workday" : and(all.map((d) => DAYS[d]!));
}

export function everyInWords(ms: number): string {
  for (const [size, unit] of [[86_400_000, "day"], [3_600_000, "hour"], [60_000, "minute"]] as const) if (ms % size === 0) return every(ms / size, unit);
  return every(Math.round(ms / 1000), "second");
}

/** Numbers, lists and ranges of one field; null for anything else. */
function numbers(field: string): number[] | null {
  const found: number[] = [];
  for (const part of field.split(",")) {
    const [, from, to] = /^(\d{1,2})(?:-(\d{1,2}))?$/.exec(part) ?? [];
    if (from === undefined || Number(to ?? from) < Number(from)) return null;
    for (let n = Number(from); n <= Number(to ?? from); n += 1) found.push(n);
  }
  return found;
}

export function cronInWords(expression: string): string {
  const plain = `By the rule ${expression}`;
  const fields = expression.trim().split(/\s+/);
  if (fields.length !== 5) return plain;
  const [minute, hour, day, month, weekday] = fields as [string, string, string, string, string];
  if (month !== "*") return plain;
  const always = day === "*" && weekday === "*";
  const step = /^\*\/(\d+)$/;
  if (always && hour === "*") {
    if (minute === "*") return every(1, "minute");
    const n = Number(step.exec(minute)?.[1]);
    // With another number the last step of the hour is shorter.
    if (n > 0 && 60 % n === 0) return every(n, "minute");
  }
  if (!/^\d+$/.test(minute)) return plain;
  const past = Number(minute) === 0 ? "" : ` at minute ${Number(minute)}`;
  if (always && hour === "*") return `${every(1, "hour")}${past}`;
  const hours = Number(step.exec(hour)?.[1]);
  if (always && hours > 0 && 24 % hours === 0) return `${every(hours, "hour")}${past}`;
  const at = numbers(hour)?.map((h) => `${h}:${minute.padStart(2, "0")}`);
  if (!at) return plain;
  if (always) return `Every day at ${and(at)}`;
  const days = numbers(weekday);
  if (day === "*" && days) return `Every ${onDays(days)} at ${and(at)}`;
  const dates = numbers(day);
  return weekday === "*" && dates ? `Every month on day ${and(dates.map(String))} at ${and(at)}` : plain;
}

/** A rule of the hub. Null for a kind that is not known here. */
export function hubRuleInWords(rule: Record<string, unknown>): string | null {
  const times = Array.isArray(rule.at) ? rule.at.map((t) => String(t).replace(/^0(\d)/, "$1")) : [];
  const n = typeof rule.every === "number" ? rule.every : 1;
  const unit = (one: string) => (n < ORDINAL.length ? `${ORDINAL[n]}${one}` : `${n}th ${one}`);
  const until = typeof rule.until === "string" ? `, until ${rule.until}` : "";
  switch (rule.type) {
    case "once":
      return `Once, ${String(rule.at).replace("T", " ")}`;
    case "interval":
      return typeof rule.minutes === "number" ? everyInWords(rule.minutes * 60_000) : null;
    case "daily":
      return `Every ${unit("day")} at ${and(times)}${until}`;
    case "weekly": {
      const days = (Array.isArray(rule.days) ? rule.days : []).map((d) => DAYS.findIndex((name) => name.toLowerCase().startsWith(String(d).toLowerCase())));
      return days.length === 0 || days.includes(-1) ? null : `Every ${unit(onDays(days))} at ${and(times)}${until}`;
    }
    case "monthly":
      return `Every ${unit("month")} on day ${rule.day} at ${and(times)}${until}`;
    default:
      return null;
  }
}
