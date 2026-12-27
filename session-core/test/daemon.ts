// The fake daemon as a program, for the tests of the apps: `node test/daemon.ts [port of the controls]`.
// Prints one line of JSON with the pairing link and the address of the controls, and ends when its input ends. With
// DIRECT=1 it is reached at `url` in place of the pairing link.
// A control is a POST of {"do": <method of FakeDaemon>, "args": [...]}; {"get": <field>} reads a field.
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { text } from "node:stream/consumers";
import { FakeDaemon } from "./fake-daemon.ts";

const daemon = (await new FakeDaemon({ ...(process.env.DIRECT ? {} : { encrypted: "protected" as const }), ...(process.env.PASSWORD ? { password: process.env.PASSWORD } : {}) }).start()) as any;
const controls = createServer(async (request, response) => {
  const { do: method, args = [], get } = JSON.parse(await text(request));
  const value = get ? daemon[get] : await daemon[method](...args);
  // The daemon itself, as returned by `start`, is nothing to send.
  response.end(JSON.stringify(value === daemon ? null : (value ?? null)));
});
controls.listen(Number(process.argv[2] ?? 0), "127.0.0.1", () => {
  const { port } = controls.address() as AddressInfo;
  console.log(JSON.stringify({ offer: daemon.offer, url: daemon.url, relay: Number(new URL(daemon.url).port), controls: port }));
});
process.stdin.on("end", () => process.exit(0)).resume();
