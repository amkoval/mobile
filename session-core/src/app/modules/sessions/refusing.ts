// Refuses a request for a permission that waits at the hub. Nothing here or behind it can allow one.
import { AppProblem, type HubCall } from "../../contract.ts";
import { AGAIN, codeOf, isUnsure } from "./hub.ts";

type Deny = Extract<HubCall, { do: "permission_deny" }>;

export class Refusing {
  private readonly send: (call: Deny) => Promise<unknown>;
  private readonly checkOf: (id: string, request: string | null) => Promise<string | undefined>;
  private readonly going = new Map<string, Promise<void>>();
  /** Those without an answer: refused again, they are the same request. */
  private readonly unsure = new Map<string, Deny>();
  /** This hub has no route for it. A hub that does not list its functions tells it only then. */
  missing = false;

  constructor(send: (call: Deny) => Promise<unknown>, checkOf: (id: string, request: string | null) => Promise<string | undefined>) {
    this.send = send;
    this.checkOf = checkOf;
  }

  /** `check`: of what the user saw. Without it, the one of now. */
  refuse(id: string, request: string | null, check?: string): Promise<void> {
    const key = JSON.stringify([id, request]);
    const now = this.going.get(key) ?? this.run(key, id, request, check).finally(() => this.going.delete(key));
    this.going.set(key, now);
    return now;
  }

  private async run(key: string, id: string, request: string | null, seen?: string): Promise<void> {
    let call = this.unsure.get(key);
    if (!call || (seen !== undefined && seen !== call.body.check)) {
      const check = seen ?? (await this.checkOf(id, request).catch((error) => {
        // Nothing was sent yet, so it cannot have been done.
        throw this.said(codeOf(error) === "no_answer" ? new AppProblem("unreachable") : error);
      }));
      if (check === undefined) throw new AppProblem("no_longer_open");
      call = { do: "permission_deny", permission: id, body: { request_id: crypto.randomUUID(), ...(request === null ? {} : { permission_id: request }), check } };
    }
    try {
      await this.send(call).catch(async (error) => {
        if (!isUnsure(error)) throw error;
        await new Promise((resolve) => setTimeout(resolve, AGAIN));
        // An error that says that nothing was done now does not say it of the first time.
        await this.send(call!).catch((later) => {
          throw codeOf(later) === "no_longer_open" ? later : error;
        });
      });
      this.unsure.delete(key);
    } catch (error) {
      if (isUnsure(error)) {
        this.unsure.set(key, call);
        throw new AppProblem("no_answer");
      }
      this.unsure.delete(key);
      throw this.said(error);
    }
  }

  private said(error: unknown): unknown {
    if (!["not_known", "not_supported"].includes(codeOf(error))) return error;
    this.missing = true;
    return new AppProblem("use_hub");
  }
}
