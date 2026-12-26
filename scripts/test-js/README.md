# JS tests

Tests of the page's own modules. A suite is `<name>.test.mjs` in this directory, run by Node's built-in runner with no
dependency installed, on stand-ins for what the modules touch of the browser.

## Do

- **Run `make test-js` after a change to a module that a suite imports.** Search this directory for the module's name.
- **Put the stand-ins in place before the first `import()` of a module of the page**, as a static import would load
  first.
- **Have a module read a browser storage only behind a stand-in.** Node has storages of its own from version 25 on,
  which keep what one test wrote for the next. `make test-js` turns them off (`--no-experimental-webstorage`): pass the
  flag when you run one suite by hand.
- **Write a test for Linux, macOS and Windows.** The jars workflow runs the suites on all three.
- **Add to this guide only what earns a place**, and keep it under 4 KB (**What earns a place here**,
  `docs/testing-patterns.md`). A stand-in's comment tells what it does.

## Stand-ins

They are in `stand-ins.mjs`:

| The module needs | Use |
|---|---|
| Alpine, the document or the HTTP client | `standInForBrowser({ page, http })` |
| The HTTP client itself | A `globalThis.XMLHttpRequest` of the suite's that extends `StandInRequest` (`http-client.test.mjs`) |
| The browser's storages alone | `standInForStorage()`. Clear both in `beforeEach` |
| A storage that remembers | `globalThis.localStorage = keepingStorage()` in `beforeEach`. Those of `standInForBrowser` drop what is written |
| A storage that the browser refuses | `refusingStorage()`, set as late in the test as it allows: from there on every module that reads the storage gets it |
| Elements that it builds | `StandInElement` (`folder-menu.test.mjs`) |
| The reloads that follow a change to assets | `notingReloads(note)`, and `EVERY_COUNT` for those that are counts |
| htmx | A `globalThis.htmx` of the suite's that notes each request (`batch-op.test.mjs`), or holds it until the test answers and tells of it by htmx's own events (`batch-op-dialog.test.mjs`) |

## Requests and time

- **Hold a request back to test what happens while it is out**: the stand-in answers a promise that the test resolves
  (`selection.test.mjs`).
- **A dialog ignores a press in its first half second**, and the later clicks of a double click
  (`js/common/stray-press.js`). A suite that submits one mocks `performance.now` so that time passes. A script that
  drives a browser waits half a second after a dialog shows, or presses again.
- **Under a mocked `setTimeout`** (`t.mock.timers`) let what was held back go on with `setImmediate`: `turn()` waits for
  a timer that the mocked clock never reaches (`external-folders.test.mjs`).
