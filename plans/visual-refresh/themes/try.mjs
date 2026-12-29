import { chromium } from "../../../scripts/guide-figures/node_modules/playwright-core/index.mjs"
import { readFileSync } from "node:fs"

const [theme, url = "http://localhost:8080/"] = process.argv.slice(2)
if (!theme) {
    console.error("usage: node try.mjs <theme file> [url]")
    process.exit(1)
}
const css = readFileSync(new URL(theme, import.meta.url), "utf8")
const browser = await chromium.launch({ headless: false })
const context = await browser.newContext({ viewport: null })
await context.addInitScript((text) => {
    addEventListener("DOMContentLoaded", () => {
        const style = document.createElement("style")
        style.textContent = text
        document.head.append(style)
    })
}, css)
const page = await context.newPage()
await page.goto(url)
page.on("close", () => browser.close())
