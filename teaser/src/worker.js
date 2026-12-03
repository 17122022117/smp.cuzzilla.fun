// Cloudflare Worker entry. Data comes from the generated (gitignored) module, built by build.mjs from private/.
import { handle } from "./core.js";
import { ENTRIES, MEDIA, TARGET } from "./schedule.gen.js";

const DATA = { entries: ENTRIES, media: MEDIA, target: TARGET };

export default {
  fetch(request, env) {
    return handle(request, env, DATA);
  },
};
