// The modules of the app. A new one is a folder in modules/ and one entry here.
import type { Definition } from "./module.ts";
import { dashboard } from "./modules/dashboard/module.ts";
import { sessions } from "./modules/sessions/module.ts";

export const MODULES: readonly Definition[] = [dashboard, sessions];
