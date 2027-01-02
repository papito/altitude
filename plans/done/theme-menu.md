# Theme menu: pick any theme in the app, live

Source: [Trello 1232, "Let users switch looks in the app, live"](https://trello.com/c/vF4LJu5Y/1232-let-users-switch-looks-in-the-app-live)

## In plain words

Today a small button in the bar at the top switches between light and dark. The app also has three more dark styles, but
only the person who runs the server can turn one on, for everybody, with a restart.

After this change the button opens a menu of five themes. You click one and the page changes at once. The menu stays open,
so you can try the next one.

```
 palette icon ──► ☀ Light
                  ☾ Default dark
                  ☾ Darkroom        ──► the page changes ──► this browser remembers it
                  ☾ Contact sheet
                  ☾ Blueprint
```

It works because every page now loads the colors of all five themes, and a label on the page says which one to use.
Picking a theme only changes the label. When a page opens, a tiny script reads the remembered choice and sets the label
before anything is drawn, so the wrong colors never flash.

| You are | You see |
|---|---|
| in a browser where nobody picked | Default dark |
| in a browser where somebody picked | that theme, on the login page too |
| on another device | Default dark, until you pick there |

The work comes in three parts: the menu, then removing the server's setting that nobody needs any more, then the same
menu in the Style Guide, our own page for checking how everything looks.

## Goals

- Each person picks one of the app's five themes from a menu in the nav, and the page changes at once, with no reload.
- Each browser remembers its own choice, and shows it from the first paint.
- "Theme" is the one word for what the code and the glossary called a look.
- The Style Guide can show every theme, with the values that the theme really has.

Out of scope: a choice stored on the account, other open tabs following a pick, a theme menu on the login, migration and
Setup pages, new themes.

## Decisions

| Concern | Decision |
|---|---|
| Storage | Per browser, in `localStorage` under the existing `theme` key. It holds one of five names. |
| Names | `light`, `dark`, `darkroom`, `contact-sheet`, `blueprint`. A stored `light` or `dark` stays valid, so nothing is converted. |
| Labels | Light, Default dark, Darkroom, Contact sheet, Blueprint, in this order. |
| Place | The sun/moon button of the nav becomes a menu with a palette icon (`fa-palette`). Its tooltip names the current theme. User Preferences does not change. |
| Marks | A sun before Light, a moon before each of the others. |
| After a pick | The menu stays open, to try several themes in a row. Esc or a click elsewhere closes it. |
| No choice yet | Default dark. The same for a stored name that no longer exists, and where storage is blocked. |
| Server | Knows nothing about themes. `ui.look` and `ALTITUDE_UI_LOOK` go, with no replacement and no fallback. |
| CSS | `data-theme` on the root element holds the name, and a theme is one `:root[data-theme="<name>"]` block. No second attribute, so the rules that test for `data-theme="light"` stay as they are. |
| Other open tabs | Keep their theme until they are reloaded, as today. Two windows can then show two themes side by side. |
| Style Guide | The same menu replaces its Light/Dark buttons. |

The glossary entry **Theme** in `CONTEXT.md` already replaces **Look**.

## Tasks

### Group 1: Themes in the browser

1. **Move the theme files into the bundle.** Rename `static/css/looks/` to `static/css/themes/`, import the three files in
   `app.css`, and change each selector to `:root[data-theme="<name>"]`. Remove the look's stylesheet link from
   `includes/header_common`. *Why:* a switch without a reload needs every theme on the page, and they add only 2.4 KB.
2. **Update the Stylelint rule** for these files to the new folder, selector and messages (`stylelint.config.js`).
   *Why:* the rule enforces the old selector and would reject task 1.
3. **Let `theme-boot.js` and `common/theme.js` take any theme name.** Both set `data-theme` to the name, and the color
   scheme to light for `light` and dark for the rest. In `theme.js`, `THEMES` and `inTheme` mean the two color schemes:
   rename them so, and give the Style Guide's color helpers the scheme, not the theme name. Remove `toggleTheme`.
   *Why:* the name and light/dark are now two different things, and the old code uses one value for both.
4. **Let a choice menu stay open and show a fixed icon** (`common/context-menu-markup.js`). One host attribute leaves out
   the close on a pick, and the compact variant uses the host's icon when it has one. *Why:* no other menu needs either, so
   both are options of the shared control instead of a second one.
5. **Add `includes/theme_menu`, and use it in the nav** in place of the sun/moon button. It takes the host's ID and trigger
   class, and holds the five options. The host has `hx-preserve`, as the Library menu does, so that a reload of the nav
   keeps the menu. Remove the CSS that swapped the sun and the moon.
6. **Apply a pick in `global.js`**, which runs on every page. It marks the current theme before the menus are built, and
   after a pick renews the mark and the tooltip of every theme menu on the page. A pick fires `themeChanged`, so the Edit
   panel draws its curve again.
7. **Point the contrast check at `css/themes/`** instead of `Look.scala`. *Why:* group 2 deletes that file.
8. **Update Help and the guides.** `help/22-account.md`: "Switch between light and dark" becomes choosing a theme.
   `help/01-tour.md`: the entry for the button. `docs/ui/themes.md`: "look" becomes "theme", with the new selector.
   `docs/ui/dialogs.md`: the option to stay open. `docs/ui/pages.md`: the theme menu among what a reload of the nav keeps.

### Group 2: Remove the server's setting

Merge it right after group 1. Between the two, the server still reads `ui.look`, but it does nothing.

9. **Delete the setting from the server**: `Look.scala`, `App.look`, `Altitude.lookOf` and its call in `prepareConfig`, and
   `Const.Conf.UI_LOOK`. *Why:* choosing a look was its only job, and the menu does that now.
10. **Delete it from the config**: `reference.conf`, `environment.conf`, `.env.example`, `compose.yaml` and
    `application-dev.conf.example`.
11. **Skip the `themes` folder in `StyleGuideScan`**, as it skips `lib`, in place of the file names that
    `StyleGuideController` took from `Look`.
12. **Remove the `look` option from the guide figures' build** (`build.mjs`, `screenshots.mjs`, `seeded.mjs`,
    `server.mjs`). *Why:* it only sets `ALTITUDE_UI_LOOK`, and no scene uses it.

### Group 3: Style Guide

13. **Put the theme menu in the Style Guide's list on the left**, in place of the Light/Dark buttons, and remove `isTheme`
    and `setTheme`. *Why:* the nav scrolls away on this page and the list does not, so a theme can be tried at any section.
14. **Show the current theme's own values.** Where the theme's block declares a token, `style-guide.js` uses that
    declaration, read from the loaded stylesheet, instead of the one in `core.css`. *Why:* today the sample is right and its
    text is wrong. In Blueprint `--cell-gap` is drawn at `--space-4` and labelled `var(--space-3)`.

## Tests

| # | Group | Where | What it covers |
|---|---|---|---|
| 1 | 1 | `IndexControllerTests`, replaces the test of the look's stylesheet | The main page and the login page run the boot script. The nav has the theme menu. |
| 2 | 1 | `scripts/test-js/theme.test.mjs`, new | First paint, one table: a stored theme is shown. Nothing stored, an unknown name and blocked storage give the dark color scheme. |
| 3 | 1 | The same file | For each of the five themes, the root element is the same after a pick and after the next load. It keeps `theme-boot.js` in step with `theme.js`, which it cannot import. |
| 4 | 1 | `scripts/checks/themes.test.mjs`, new | Each file in `css/themes/` is imported by `app.css`, its selector has the file's name, and the menu offers it. The menu offers no dark theme without a file but Default dark. |
| 5 | 2 | `StartupConfigTests` | The test of an unknown look is deleted. The test of the variables loses its `ALTITUDE_UI_LOOK` lines. |

The contrast check keeps covering every theme (task 7).

To check in the browser, in each theme:

- The menu stays open and in place through several picks, by mouse and by keyboard.
- The grid, an open Edit panel's curve, and the Style Guide's values change at once.
- A reload shows the picked theme with no flash of another one.
- The login page shows the picked theme.

## After the change

The nav's last icon changes, so every guide figure and screenshot that shows the right end of the nav is stale, such as
`tour-nav`. They are rebuilt only when asked (`make guide-figures`, `make screenshots`).
