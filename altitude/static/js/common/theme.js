import { Const } from "../constants.js"
import { splitOutsideParentheses } from "./token-kinds.js"

export const THEMES = ["light", "dark"]
const LIGHT_DARK = /^light-dark\((.*)\)$/s

export function themeOrStylesheets(theme) {
    return THEMES.includes(theme)
        ? theme
        : getComputedStyle(document.documentElement).colorScheme
}

export function rememberedTheme() {
    return themeOrStylesheets(localStorage.getItem(Const.localStore.theme))
}

export function applyTheme(theme) {
    document.documentElement.style.colorScheme = theme
    document.documentElement.dataset.theme = theme
}

export function chooseTheme(theme) {
    applyTheme(theme)
    localStorage.setItem(Const.localStore.theme, theme)
    document.body.dispatchEvent(
        new CustomEvent(Const.events.themeChanged, { detail: { theme } }),
    )
}

export function toggleTheme() {
    chooseTheme(themeOrStylesheets() === "light" ? "dark" : "light")
}

export function resolveColor(value) {
    const probeEl = document.createElement("span")
    probeEl.style.color = value
    document.body.appendChild(probeEl)
    const color = getComputedStyle(probeEl).color
    probeEl.remove()
    return color
}

export function inTheme(theme, resolve) {
    const rootStyle = document.documentElement.style
    const shownScheme = rootStyle.colorScheme

    rootStyle.colorScheme = theme
    const result = resolve()
    rootStyle.colorScheme = shownScheme
    return result
}

export function themeColorsOf(value) {
    const [, colors] = value.match(LIGHT_DARK) ?? []
    const parts =
        colors === undefined ? [] : splitOutsideParentheses(colors, ",")

    return parts.length === THEMES.length ? parts : null
}

export function withThemeColor(value, theme, color) {
    const colors = themeColorsOf(value)
    if (!colors) {
        return color
    }

    colors[THEMES.indexOf(theme)] = color
    return `light-dark(${colors.join(", ")})`
}
