// The core of the whole app in a web page.
import { inPage } from "../page.ts";
import { serve } from "../serve.ts";
import { AppCore } from "./shell.ts";

inPage((post) => serve(post, AppCore));