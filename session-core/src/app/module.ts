// What a module is. A module is part of our own code: a folder in modules/ and one entry in registry.ts.
import type * as z from "zod";
import type { Event, Result, Session } from "../contract.ts";
import type { Dictation, Listed, ScheduleLink } from "../paseo.ts";
import type { Ask, Permission, Platform, Service } from "./contract.ts";

export { type PaseoSchedule, type PaseoScheduleRuns, type ScheduleLink, ScheduleRefusal } from "../paseo.ts";

/** What an action gives back, beside that it was done. */
export type Done = Omit<Extract<Result, { ok: true }>, "type" | "id" | "ok"> & { folder?: string };
type Answer = Done | void | Promise<Done | void>;

export interface Place {
  path: string;
  /** One of the module's routes, and the parts of the path it names. */
  route: string;
  params: Record<string, string>;
}

/** The sessions of the computer, as the service `paseo` gives them: the session contract, within the core. */
export interface Paseo {
  handle(command: unknown): Promise<void>;
  session(id: string): Session | undefined;
  /** All of them, whatever the view shows. `current` is false while they are from before. */
  listed(): { computer: { server: string; name: string | null } | null; current: boolean; sessions: Listed[] };
  coordinator(): string | undefined;
  dictate(heard: (text: string) => void): Dictation;
  askSchedules(on: boolean): void;
  scheduleRight(): "not_asked" | "not_given" | "asked";
  scheduleLink(): ScheduleLink | null;
}

/** All a module can reach. What it did not declare is refused with `not_declared`. */
export interface Context<Part = unknown> {
  /** Shows a part, or a new state of it. */
  show(part: Part): void;
  /** Tells of a problem that no command asked for. */
  failed(error: unknown): void;
  /** Service of the host; the value is checked by the module. */
  ask(ask: Ask): Promise<unknown>;
  /** The texts this module saved, and only its own. */
  saved(): Record<string, string>;
  save(key: string, value: string | null): void;
  paseo(emit: (event: Event) => void): Paseo;
}

export interface Module<Action = unknown, Told = unknown> {
  /** In front, at this place; also when the place changes. Before the first one the module uses no network and no timer. */
  show(place: Place): void;
  /** No longer in front: nothing runs that only the screen needs. */
  hide(): void;
  /** The end. */
  stop(): void;
  /** A new window: shows every part again. */
  attach(): void;
  act(action: Action, again: boolean): Answer;
  /** What the host says; see `told`. */
  tell?(command: Told): Answer;
}

export interface Definition {
  id: string;
  title: string;
  icon: string;
  /** Place in the list; see the README for those kept free. */
  order: number;
  platforms: readonly Platform[];
  /** The first one is the module's id, its first screen; the others such as `sessions/:session`. */
  routes: readonly [string, ...string[]];
  services: readonly Service[];
  permissions: readonly Permission[];
  /** Actions that can be given a second time without harm, after a core that ended during the first. */
  repeat: readonly string[];
  action: z.ZodType;
  part: z.ZodType;
  /** What only the host may say to this module. */
  told?: z.ZodType;
  create(context: Context): Module;
}

/** Ties the types of a module to its schemas. */
export function defineModule<A extends z.ZodType, P extends z.ZodType, T extends z.ZodType = z.ZodNever>(
  definition: Omit<Definition, "action" | "part" | "told" | "create"> & {
    action: A;
    part: P;
    told?: T;
    create(context: Context<z.infer<P>>): Module<z.infer<A>, z.infer<T>>;
  },
): Definition {
  return definition as unknown as Definition;
}

/** A path of these parts. */
export const pathOf = (...parts: string[]): string => parts.map(encodeURIComponent).join("/");

/** Null when none of the routes fits. */
export function placeOf(path: string, routes: readonly string[]): Place | null {
  const parts = path.split("/");
  for (const route of routes) {
    const names = route.split("/");
    if (names.length !== parts.length) continue;
    const params: Record<string, string> = {};
    try {
      const fits = names.every((name, i) => {
        const part = decodeURIComponent(parts[i]!);
        if (!name.startsWith(":")) return name === part;
        params[name.slice(1)] = part;
        return part !== "";
      });
      if (fits) return { path, route, params };
    } catch {
      return null; // Not percent-encoded as it should be.
    }
  }
  return null;
}
