import { test } from "node:test"
import assert from "node:assert/strict"
import { basename } from "node:path"

import { files, read } from "./sources.mjs"

const MENU = "altitude/views/includes/theme_menu.scala.html"
const WITHOUT_FILE = ["light", "dark"]

const themeFiles = files(/^altitude\/static\/css\/themes\/[^/]+\.css$/)
const names = themeFiles.map((path) => basename(path, ".css"))

test("Each theme file is in the bundle, under a selector with its own name", () => {
    const bundle = read("altitude/static/css/app.css")

    const faults = themeFiles.flatMap((path, index) => {
        const name = names[index]
        return [
            bundle.includes(`@import "themes/${name}.css";`)
                ? []
                : `${path}: import it in css/app.css`,
            read(path).startsWith(`:root[data-theme="${name}"] {`)
                ? []
                : `${path}: make its selector :root[data-theme="${name}"]`,
        ].flat()
    })
    assert.ok(themeFiles.length > 0, "No themes in css/themes/")
    assert.deepEqual(faults, [])
})

test("The theme menu offers Light, Default dark and every theme with a file, and no other", () => {
    const offered = [...read(MENU).matchAll(/data-app-theme="([\w-]+)"/g)].map(
        ([, name]) => name,
    )

    assert.deepEqual(
        offered.toSorted(),
        [...WITHOUT_FILE, ...names].toSorted(),
        `Give each file in css/themes/ one option in ${MENU}, and each option but light and dark a file`,
    )
})
