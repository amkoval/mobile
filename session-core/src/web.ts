// The core in a web page without content, for a host with a web view. The host gives the page a channel under the name
// `aiHubHost` (Android: WebViewCompat.addWebMessageListener) or uses the one a WebView2 has.
import { serve } from "./serve.ts";

interface Channel {
  postMessage(text: string): void;
  addEventListener(type: "message", listener: (event: { data: unknown }) => void): void;
}

const scope = globalThis as unknown as { aiHubHost?: Channel; chrome?: { webview?: Channel } };
const channel = scope.aiHubHost ?? scope.chrome?.webview;
if (!channel) throw new Error("No host channel.");
const receive = serve((text) => channel.postMessage(text));
channel.addEventListener("message", ({ data }) => receive(data));
