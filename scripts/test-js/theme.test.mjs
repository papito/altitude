/**
 * The theme a page shows: what `js/theme-boot.js` sets before the first paint, and what a pick sets
 * (`js/common/theme.js`). Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import { runInNewContext } from "node:vm"
import {
    keepingStorage,
    refusingStorage,
    standInForBrowser,
} from "./stand-ins.mjs"

const read = (path) =>
    readFileSync(new URL(`../../altitude/${path}`, import.meta.url), "utf8")

const BOOT = read("static/js/theme-boot.js")
const HEADER = read("views/includes/header_common.scala.html")
const [, KEY] = HEADER.match(/theme-boot\.js" data-key="([^"]+)"/)
const [, PAGE_SCHEME] = HEADER.match(/name="color-scheme" content="([^"]+)"/)

standInForBrowser()
const { chooseTheme } = await import("../../altitude/static/js/common/theme.js")

const newRoot = () => ({ dataset: {}, style: {} })

/** The root element of a page just loaded, as the boot script leaves it */
function load() {
    const documentElement = newRoot()
    runInNewContext(BOOT, {
        localStorage,
        document: { documentElement, currentScript: { dataset: { key: KEY } } },
    })
    return documentElement
}

const schemeOn = (root) => root.style.colorScheme || PAGE_SCHEME

beforeEach(() => {
    globalThis.localStorage = keepingStorage()
    document.documentElement = newRoot()
})

test("The first paint shows the stored theme, and the dark color scheme where no known theme is stored", () => {
    const storing = (theme) => keepingStorage(new Map([[KEY, theme]]))

    for (const [what, storage, theme, scheme] of [
        ["Light", storing("light"), "light", "light"],
        ["Blueprint", storing("blueprint"), "blueprint", "dark"],
        ["nothing", keepingStorage(), undefined, "dark"],
        ["an unknown name", storing("sepia"), "sepia", "dark"],
        ["blocked storage", refusingStorage(), undefined, "dark"],
    ]) {
        globalThis.localStorage = storage

        const root = load()

        assert.equal(root.dataset.theme, theme, what)
        assert.equal(schemeOn(root), scheme, what)
    }
})

test("The next load shows a picked theme just as the pick did", () => {
    for (const theme of [
        "light",
        "dark",
        "darkroom",
        "contact-sheet",
        "blueprint",
    ]) {
        chooseTheme(theme)

        assert.equal(document.documentElement.dataset.theme, theme)
        assert.deepEqual(load(), document.documentElement, theme)
    }
})
