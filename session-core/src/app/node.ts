// The core of the whole app as a program.
import { inProgram } from "../lines.ts";
import { serve } from "../serve.ts";
import { AppCore } from "./shell.ts";

inProgram((post) => serve(post, AppCore));