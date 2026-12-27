// The session core as a program, for a host that can start one.
import { inProgram } from "./lines.ts";
import { serve } from "./serve.ts";

inProgram(serve);