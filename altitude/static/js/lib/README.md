# Vendored front-end libraries

There is no bundler and no npm runtime dependency. Each file is copied verbatim from the upstream release listed here, so
that it can be checked byte for byte against its source. Only `alpine.esm.min.js` (**The Alpine patch**) and
`alpine-focus.esm.js` (**The focus plugin's patches**) have local patches. Update the table whenever a file is replaced.

| File | Library | Version | Source and license |
|---|---|---|---|
| `htmx.min.js` | htmx | 4.0.0 | `dist/htmx.min.js` in https://registry.npmjs.org/htmx.org/-/htmx.org-4.0.0.tgz |
| `hx-ws.js` | htmx WebSocket extension | 4.0.0 | `dist/ext/hx-ws.js` in the same tarball |
| `json-enc.js` | htmx 4 community `json-enc` | commit `9a8186c` (2026-03-04) | https://github.com/bigskysoftware/htmx-4-community-extensions/blob/9a8186c71ac612fd398c2a7a27fb80534c1bd886/src/json-enc/json-enc.js |
| `alpine.esm.min.js` | Alpine.js | 3.13.10 | https://www.npmjs.com/package/alpinejs |
| `alpine-focus.esm.js` | Alpine.js focus plugin (`x-trap`) | 3.13.10 | `dist/module.esm.js` in https://registry.npmjs.org/@alpinejs/focus/-/focus-3.13.10.tgz (bundles focus-trap 6.9.4 and tabbable 5.3.3, MIT) |
| `interact.min.js` | interact.js | 1.10.27 | https://www.npmjs.com/package/interactjs |
| `split.es.js` | Split.js | not recorded | https://www.npmjs.com/package/split.js |
| `leaflet.js` | Leaflet | 1.9.4 | `dist/leaflet.js` in https://registry.npmjs.org/leaflet/-/leaflet-1.9.4.tgz; its BSD-2 license is `leaflet.LICENSE`. `dist/leaflet.css` of the same tarball is `static/css/leaflet.css`; the marker images it references are not vendored, every pin is an `L.divIcon` |
| `supercluster.min.js` | supercluster | 9.1.0 | `dist/supercluster.min.js` in https://registry.npmjs.org/supercluster/-/supercluster-9.1.0.tgz (kdbush is bundled); its ISC license is `supercluster.LICENSE` |
| `viselect.esm.js` | Viselect (`@viselect/vanilla`) | 3.9.0 | `dist/viselect.mjs` in https://registry.npmjs.org/@viselect/vanilla/-/vanilla-3.9.0.tgz; renamed to `.js` so it is served as JavaScript. Its MIT license is `viselect.LICENSE` |
| `media-chrome.js` | media-chrome | 4.19.2 | `dist/iife/index.js` in https://registry.npmjs.org/media-chrome/-/media-chrome-4.19.2.tgz, renamed; its MIT license is `media-chrome.LICENSE` |
| `flatpickr.min.js` | Flatpickr | 4.6.13 | `dist/flatpickr.min.js` in https://registry.npmjs.org/flatpickr/-/flatpickr-4.6.13.tgz; its MIT license (`LICENSE.md` of the tarball) is `flatpickr.LICENSE`. `dist/flatpickr.css` of the same tarball is `static/css/flatpickr.css` |
| `static/webfonts/inter-*.woff2` | Inter | 6.0.1 | The `wght-normal` files of `files/` in https://registry.npmjs.org/@fontsource-variable/inter/-/inter-6.0.1.tgz; its OFL license is `inter.LICENSE` beside them. The `@font-face` rules of its `index.css`, unicode ranges included, are in `core.css` |
| `static/webfonts/jetbrains-mono-*.woff2` | JetBrains Mono | 6.0.1 | The same from https://registry.npmjs.org/@fontsource-variable/jetbrains-mono/-/jetbrains-mono-6.0.1.tgz; its OFL license is `jetbrains-mono.LICENSE` |
| `tokentweak.js` | tokentweak | 0.3.0 | `dist/tokentweak.js` in `tokentweak-0.3.0.tgz` (`npm pack` of the author's own package, built from `~/projects/tokentweak`; not on the registry yet); its MIT license is `tokentweak.LICENSE`. Refreshed by `make vendor-tokentweak`, below |
| `tokentweak-boot.js` | tokentweak boot script | 0.3.0 | `dist/boot.js` in the same tarball, renamed |

**tokentweak** is dev only and off (**Design tweaks**, `docs/ui/themes.md`). `make vendor-tokentweak` replaces its three
files. `TOKENTWEAK` names a registry version (the default is `latest`), an `npm pack` tarball, or a checkout, which is
packed as it stands, so run `npm run build` there first. Update the two rows above by hand.

`json-enc.js` and `hx-ws.js` are htmx extensions, which start by being on the page as a `defer` script: a page with JSON
forms links the first, one with a WebSocket the second. htmx's `hx-alpine-compat.js` is left out on purpose: the app
morphs only markup that has no Alpine in it (**HTMX 4 conventions**, `docs/ui/wiring.md`), and Alpine's own mutation
observer initializes swapped-in markup.

## The Alpine patch

Releasing an element's effect also takes it off the job queue (`Ee(i)`, upstream's `dequeueJob`). Otherwise an effect
queued just before its element is cleaned up still runs, and an `x-for` in replaced results throws. Alpine 3.14.3 has its
own fix, so an upgrade to it or later drops this patch.

## The focus plugin's patches

Upgrade `alpine-focus.esm.js` only with these three carried over:

1. **Delayed activation is canceled** when the trap is released or its element is removed. Otherwise a closed dialog
   intercepts Tab.
2. **Every trap gets `tabbableOptions: { getShadowRoot: true }`**, so controls inside open shadow roots count as inside
   it. Otherwise Tab cannot enter the sliders of asset detail's video player, and the focus is pulled back to the control
   before them.
3. **The checked radio of a group is looked up once for a pass over the candidates** (`checkedRadios`, in tabbable), not
   once for each radio, and `isNodeMatchingSelectorTabbable` asks about it after its other tests, so only for the radios
   on show. The answers are the same. Otherwise the Move to folder dialog, with a radio for each folder of the Library,
   freezes the page for a second at each Tab.

## Adding a library

1. Copy the upstream release file unchanged, renaming it only so it is served as JavaScript (`.mjs` to `.js`), and add
   its row to the table with the tarball path it came from. Its license goes next to it as `<name>.LICENSE` unless the
   file's own header carries it. A local patch is described in this README.
2. Prefer the library's ES module build. Modules on every page that uses it import it statically from `lib/`. A module
   that only some views use takes it by `await import("../lib/<file>.js")` where the view first needs it.
3. A plain script (one that defines a global) is a `defer` `<script>` in the templates of the pages that need it at
   startup, as interact.js is, or else a `load…()` export in `js/common/vendor-loader.js`, awaited by the view. Either
   way, its global goes in `eslint.config.js`.
4. Copy a library's stylesheet unchanged to `static/css/<name>.css`, and link it on its own or load it with the script
   through `vendor-loader.js`, in a cascade layer where the application restates its look (`layeredStylesheet`). Never
   `@import` it into `static/css/app.css`: the bundle is served from `/assets/`, where the stylesheet's relative URLs
   would not resolve. Its file name goes in `StyleGuideController.excludedFiles`.
