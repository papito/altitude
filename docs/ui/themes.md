# Themes, design tokens and the style guide

The rules for every stylesheet are in **Do** of [views/AGENTS.md](../../altitude/views/AGENTS.md). Here `js/` and `css/`
are under `altitude/static/`, and templates under `altitude/views/`.

## Do

- **Leave the style guide page alone unless a shared class or variant of `core.css` or `tabs.css` is added, renamed or
  removed, or its markup changes**. Then follow **What earns a place on the page** under [Style guide](#style-guide).
- **Give every theme and semantic color a literal `light-dark(light, dark)` pair of hex values.** Text reads at least
  4.5:1 on each surface it lies on. `scripts/checks/contrast.test.mjs` checks only the pairs it lists, in each look, so
  measure any other in both themes.
- **Add no token that renames a color or mixes two** (**A new color**), a look's hook aside (**Looks**).
- **Write a look as one `:root` block of tokens**, each color a `light-dark()` pair (**Looks**).
- **Measure the TODO badges again, in every look**, after a change to `--theme-accent`, `--theme-secondary`,
  `--theme-neutral-2`, `--cell-background`, the warning, error or info color, or the tints of Triage's stripes.
  `css/includes/search_results.css` says how. No test covers them.
- **Change the theme only through `chooseTheme`** (`js/common/theme.js`), which also remembers and announces it.
- **Declare `color-scheme: dark` on an element over a pane that is dark in either theme.**
- **In a script, read a token's color as a computed `color` or `border-color`**: the custom property comes back as the
  unresolved pair. Read it at each draw, or repaint on `Const.events.themeChanged`.
- **Write a color at an alpha as `hsl(from var(--token) h s l / alpha)`.** Stylelint and `StyleGuideScan` take
  `rgb(from …)` for a literal.
- **Put what moves in a `@media (prefers-reduced-motion: no-preference)` block.** Color and shadow changes stay outside.
- **Name nothing of the Design tweaks panel outside `@if(Environment.isDev)`.**
- **Never run `make guide-figures` unless the user asks for a figure or a rebuild.** After restyling anything a guide
  figure shows, tell the user which figures are stale (**Guide figures**).

## Themes

- The app is dark, whatever the system prefers, until a browser remembers a choice.
- `js/theme-boot.js` shows the remembered theme before the first paint and can import nothing. Change in step with it
  `Const.localStore.theme` (its `data-key` in `includes/header_common`) and `applyTheme` (what it writes on `<html>`).
- Only the setup page follows no theme (`themed = false`; **Setup background**, `docs/ui/pages.md`).

## Looks

A look restyles every page but Setup. The server's config names one (`ui.look`, `Look.scala`), and
`includes/header_common` links its stylesheet, `css/looks/<name>.css`, after the bundle. The default look has no file.

- **A look's file sets tokens and nothing else**, so no stylesheet of a component names a look. What a look reshapes
  beyond a color, a radius or a font is a hook: a `:root` token of `core.css` that holds today's value and that the
  component's rule reads (`--page-background`, `--nav-background`, `--cell-*`, `--font-label`, `--tab-text-transform`).
  Add a hook only when a look needs it.
- **A look with no light theme repeats its dark color in both halves of each pair**, and its case in `Look.scala` leaves
  `hasLightScheme` off: the page then skips `theme-boot.js` and the nav has no theme switch, as the status colors of
  `core.css` would flip to light on a dark page. To finish a light theme, change the first halves and set the flag.
- A new look is a case in `Look.scala`, its file, and its name in `reference.conf`, `.env.example` and
  `README-DOCKER.md`. The contrast check reads the looks from `Look.scala`.
- A look is not bundled: its file is served from `/static/`, revalidated, so it holds no relative URL.
- The guide figures and screenshots are built in the default look.

## Color tokens

| Theme color | For |
|---|---|
| `--theme-primary` | The one hue: selected tab, focus ring, selection, drop targets, pins, a switch that is on. Not text |
| `--theme-primary-text` | The primary as text or a thin edge |
| `--theme-on-primary` | Text and glyphs on the primary (only 3.4:1 in dark) and on a solid semantic color |
| `--theme-secondary` | A surface lifted off the page: button, hovered tab, count pill |
| `--theme-accent` | Where you are and what to do next: current nav entry, main action, focused field, Triage and what is triaged |
| `--theme-on-accent` | Text on the accent and on a dialog's solid main action |
| `--theme-neutral-1` | Light in both themes: a sheen or hover veil at a low alpha, a switch's knob, a line or handle over a picture. Not a surface |
| `--theme-neutral-2` | The page, a small button, a pressed toggle segment |
| `--theme-neutral-3` | Lines and secondary text |
| `--theme-neutral-4` | Text |
| `--theme-magenta` | A spare hue where the others are taken |

Only the light theme orders the neutrals from lightest to darkest. In dark, `-1` equals `-4` by design. Set no accent or
semantic color as text on `--theme-secondary`.

**Semantic colors** (`--success-color`, `--warning-color`, `--error-color`, `--info-color`) are a status's text, icon
and edge.

- Text on a semantic fill (`--success-background-color` and its siblings), and small type on any tint, is
  `--theme-neutral-4`, with the semantic color on the edge (`.status-chip`).
- A success, warning or error button is tinted, with its color as text and edge. Only a dialog's main action is
  solid. In the results toolbar every button is clear, for the contrast of its text on the tinted groups.
- Text over a picture needs a ground of its own, such as `--scrim-color`.

**A new color** is the first of these that fits:

1. A theme or semantic color written in the rule, at an alpha if need be.
2. A veil token (a theme color or `--shadow-color` at an alpha, as `--scrim-color`), when it is translucent and several
   rules share it.
3. A `--theme-*` pair, when no role fits. A pair under another name also joins `STANDALONE_COLOR` in
   `js/common/token-kinds.js` and the `status` section of `js/design-tweaks.js`, or its card is flagged "Off palette".

A color that one component varies is a custom property that its rule declares from the tokens (`--status-color`,
`--view-tint`). A glyph is a mask over an element in the token's color (the selected cell's check,
`css/includes/search_results.css`), never an SVG with its own color.

## Borders and shadows

- A border token holds a width and a style, and the rule writes the color after it: `--theme-neutral-3` at 0.25 around a
  field, 0.3 for a line in a menu or dialog, 0.45 around a button. Focus takes `--theme-accent`, an error
  `--error-color`, and a semantic or accent button its own color.
- `--panel-border-color` is for a panel of the page, `--popover-border-color` for a floating surface.
- Every floating surface, both dialog hosts included, has one look: `--popover-background-color`,
  `--popover-backdrop-filter`, `--popover-border-color`, `--radius-large`, and
  `box-shadow: var(--sheen-shadow), var(--float-shadow)`. Only the advanced search panel differs (`--search-panel-*`,
  `--radius-xl`).

## Spacing and sizes

- A padding, margin, gap or inset is a `--space-*` step or a role token over one (`core.css`).
- Steps and sizes are in rem, to follow the browser's font size. Border widths, shadow offsets and server-set sizes
  (`--face-box`, `--preview-box`) are in px.
- A width or height that one stylesheet uses is written there: a literal where one rule reads it once, a custom property
  on the component where several do. One that several stylesheets share is a `:root` token.
- Register a token that a script reads in px with `@property` as a `<length>`, or it comes back in rem.
- A media or container query cannot read a token: write its breakpoint in rem.
- `stylelint-disable` a literal only for a distance beyond the scale, such as the room above a popover dialog that has no
  trigger.

| Radius | For |
|---|---|
| `--radius` | A rectangular box or control, a chosen filter's chip |
| `--radius-large` | A floating surface, button, page card, toggle group's track (its segments: `calc(var(--radius-large) - var(--space-1))`) |
| `--radius-small` | A badge, text-like field, row inside a floating surface |
| `--chip-border-radius` | A pill: other chips, counts, switch and progress-bar tracks |

A Person's cover Face has a radius of 25%, written in its rule.

## Type

- A font size is a step, `--font-size-xs` to `--font-size-display`. A button or menu action does not inherit the body's
  `--font-size-base`, so its rule sets it. A new step also joins `typeScale` in `js/design-tweaks.js`.
- `--font` is Inter and `--font-nav` JetBrains Mono. The app ships both (`static/webfonts/`), as no system font is on
  every machine. Text in a script that they lack falls to the system fonts after them.
- `--font-weight-semibold`, a regular 400: buttons, labels, what a dialog or notice sets off. `--letter-spacing-wide`:
  small caps. `--line-height-text`: wrapping text. `--line-height-tight`: a large headline.
- `--font-nav` (monospace): the brand, nav entries, quick search field, and identifiers or measures (username, account
  type, number field, a path that stands alone).
- A glyph's own size, in em, and its `line-height: 1` stay in its rule.

## Control states

- A new control joins the selector of the shared transition rule in `core.css`.
- A button variant sets `--button-fill`, not `background`, so the one hover rule lightens it. `.small` comes after the
  variants and sets its own fill: a small button that keeps its variant's fill declares it again.
- `.primary` (accent) is the main action of a dialog, form or panel. A destructive one is `.error`. Semantic colors say
  an outcome, not emphasis.
- A disabled control has no hover or press look (`:hover:not(:disabled)`). Dim a button whole and once, not again in a
  container that dims. Dim a menu action by its text color, or its line fades too.
- `.link-button` is for a lesser action that submits nothing.

### Keyboard focus

One `:focus-visible` rule in `core.css` draws the ring. A panel that clips its rows draws it inside
(`outline-offset: -2px`). Never remove an outline to hide the ring after a click: the browser already withholds it after
a pointer press. It does show it on a focus that a script moves once any key was pressed (Enter in a dialog), so move
focus with `js/common/focus.js`:

- A flow that gives the focus back, such as a dialog, records whether a pointer or key started it
  (`isLastPressByPointer`) and ends with `focusBack`.
- A list that builds its rows again uses `keepFocusWithin`.
- After an htmx swap, the element with the focused one's ID gets the focus and ring back by itself, even if a script
  builds it after the swap. Give such a control a stable ID.

Only these remove the ring:

- A text-like field, which has an accent edge and ring of its own (in error, its `--error-color` edge and no ring).
- The nav's quick search field (its form glows) and the input in a `.box` (the box draws edge and ring on
  `:focus-within`).
- The popover host and the general modal's box, which are no control (**Where the focus opens**, `docs/ui/dialogs.md`).

## The look of Triage and the Trash

Triage is marked by `--theme-accent` and the Trash by `--warning-color`, each at an alpha.

- The pane, which is the scroll container, is striped in `--view-tint` and `--view-stripe`. A bar that sticks inside it
  must be opaque:
  `linear-gradient(var(--view-tint, transparent), var(--view-tint, transparent)) var(--theme-neutral-2)`.
- The view band (`css/pages/index.css`) names the view in the pane's left padding. A bar that spans the pane above it
  takes a negative left margin of `--view-band-width`. One beside it stays inside the padding, at a `z-index` of 1 at
  most.

## Style guide

[style_guide.scala.html](../../altitude/views/style_guide.scala.html) is served at `/style-guide/r/:repoId`, in dev
only.

**What earns a place on the page.** It is a reference to the shared classes, not a record of the app's screens:

- A restyle needs no edit: the tokens list themselves, and the specimens use the real classes.
- Each shared class or variant, one that at least two templates or modules use, has one specimen in an existing section.
  Change or replace a specimen before adding one.
- A single feature's markup (a panel, a list, a dialog's content) has none. Its look goes in its `docs/ui/` guide, and
  only where the CSS does not already show it.
- A section has at most one short paragraph, on when to use what: no sizes, tokens or behavior that the code shows.
- Only the user adds a section or raises the limit of 450 lines, by asking for it or approving a plan that names it. At
  the limit, remove something first. A hook, `.claude/hooks/check-style-guide.sh`, checks both.

A token card's note is the comment that ends on the line right above the token, so write that comment for that one
token.

## Design tweaks

A dev-only panel that changes `:root` tokens in the running app, by the vendored `tokentweak`
([lib/README.md](../../altitude/static/js/lib/README.md)). It is off: uncomment both its script tags in
`includes/header_common`, then `Ctrl+Alt+T` opens it. `js/design-tweaks.js` repeats three things to keep in step: the
groups of `js/common/token-kinds.js` as its sections, the type scale, and the tokens that the server sets inline, with
their containers (`scopedTokens`).

## Guide figures

The user guide's figures, in `altitude/static/images/guide/`, are generated from the app. Never edit one: it
changes through its scene, and the user decides when to rebuild it
([scripts/guide-figures/README.md](../../scripts/guide-figures/README.md)).

- A change to the look of what a figure shows (results grid, explorer, a dialog, Curation, theme colors) makes it stale,
  and nothing rebuilds it.
- `scripts/guide-figures/stage.mjs` and `helpers.mjs` name selectors of the app. Renaming one breaks the figures' build,
  not the app's. Renaming `.account-keys` breaks neither, but figures then show keys that their reader may have changed.
