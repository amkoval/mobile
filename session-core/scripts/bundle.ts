// Builds what the apps ship, into dist/: each core for a web page and as a Node program, the pages, and the notices
// of every package that ended up inside. Stops when a package has no licence text.
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { type BuildOptions, build } from "esbuild";

const root = fileURLToPath(new URL("..", import.meta.url));
const dist = join(root, "dist");

// `connect-src` is open for the relay and for a computer on the same network; nothing else can be loaded.
const page = (core: string) => `<!doctype html>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self'; connect-src ws: wss:">
<title>AI Hub</title>
<script src="${core}.js"></script>
`;

/** Name, version and folder of the package a bundled file belongs to. */
function packageOf(file: string): { name: string; version: string; licence: string; folder: string } | null {
  if (!file.split(sep).includes("node_modules")) return null;
  for (let folder = dirname(file); folder !== dirname(folder); folder = dirname(folder)) {
    const path = join(folder, "package.json");
    if (!existsSync(path)) continue;
    // A package can hold inner package.json files that only say how its modules are read.
    const { name, version, license } = JSON.parse(readFileSync(path, "utf8"));
    if (name && version) return { name, version, licence: String(license ?? "see below"), folder };
  }
  throw new Error(`No package found for ${file}`);
}

function licenceText(name: string, folder: string): string {
  const file = readdirSync(folder).find((entry) => /^(licen[cs]e|copying)(\.|$)/i.test(entry));
  if (!file) throw new Error(`${name} has no licence text: it must not be shipped without one.`);
  return readFileSync(join(folder, file), "utf8");
}

async function bundle(options: BuildOptions): Promise<string[]> {
  const { metafile } = await build({ absWorkingDir: root, bundle: true, minify: true, legalComments: "none", metafile: true, logLevel: "warning", ...options });
  return Object.values(metafile!.outputs).flatMap((output) =>
    Object.entries(output.inputs).flatMap(([file, { bytesInOutput }]) => (bytesInOutput > 0 ? [resolve(root, file)] : [])),
  );
}

rmSync(dist, { recursive: true, force: true });
mkdirSync(dist);
const files: string[] = [];
// The app core contains the session core. An app ships one of them.
for (const [core, from] of [["session-core", "src"], ["app-core", "src/app"]] as const) {
  files.push(
    ...(await bundle({ entryPoints: [`${from}/web.ts`], outfile: `dist/${core}.js`, platform: "browser", format: "iife", target: "chrome111" })),
    ...(await bundle({ entryPoints: [`${from}/node.ts`], outfile: `dist/${core}.cjs`, platform: "node", format: "cjs", target: "node22" })),
  );
  writeFileSync(join(dist, `${core}.html`), page(core));
}

const packages = new Map<string, NonNullable<ReturnType<typeof packageOf>>>();
for (const file of files) {
  const found = packageOf(file);
  if (found) packages.set(`${found.name} ${found.version}`, found);
}
const texts = new Map<string, string[]>();
for (const [title, { name, licence, folder }] of [...packages].sort(([a], [b]) => a.localeCompare(b))) {
  const text = licenceText(name, folder).replaceAll("\r\n", "\n").trim();
  texts.set(text, [...(texts.get(text) ?? []), `${title} (${licence})`]);
}
const line = "=".repeat(80);
const notices = [...texts].map(([text, titles]) => `${line}\n${titles.join("\n")}\n${line}\n\n${text}\n`);
writeFileSync(
  join(dist, "NOTICES.txt"),
  `The session core of AI Hub contains these packages. They were joined into one file and minified, and are otherwise unchanged.\n\n${notices.join("\n")}`,
);
for (const file of readdirSync(dist)) console.log(`${relative(root, join(dist, file))} ${readFileSync(join(dist, file)).length} bytes`);
console.log([...packages.keys()].sort().join(", "));
