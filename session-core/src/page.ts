// The channel of a web page without content, for a host with a web view. The host gives the page a channel under the
// name `aiHubHost` (Android: WebViewCompat.addWebMessageListener) or uses the one a WebView2 has.
import type { serve } from "./serve.ts";

interface Channel {
  postMessage(text: string): void;
  addEventListener(type: "message", listener: (event: { data: unknown }) => void): void;
}

export function inPage(start: (post: Parameters<typeof serve>[0]) => ReturnType<typeof serve>): void {
  const scope = globalThis as unknown as { aiHubHost?: Channel; chrome?: { webview?: Channel } };
  const channel = scope.aiHubHost ?? scope.chrome?.webview;
  if (!channel) throw new Error("No host channel.");
  const receive = start((text) => channel.postMessage(text));
  channel.addEventListener("message", ({ data }) => receive(data));
}