import { Const } from "../constants.js"
import { splitOutsideParentheses } from "./token-kinds.js"

export const SCHEMES = ["light", "dark"]
export const DEFAULT_THEME = "dark"
const LIGHT_DARK = /^light-dark\((.*)\)$/s

export function schemeOf(theme) {
    return theme === "light" ? "light" : "dark"
}

export function shownTheme() {
    return document.documentElement.dataset.theme ?? DEFAULT_THEME
}

export function chooseTheme(theme) {
    document.documentElement.style.colorScheme = schemeOf(theme)
    document.documentElement.dataset.theme = theme
    try {
        localStorage.setItem(Const.localStore.theme, theme)
    } catch {
        // Browsers can block storage; the theme then lasts until the next load
    }
    document.body.dispatchEvent(
        new CustomEvent(Const.events.themeChanged, { detail: { theme } }),
    )
}

export function resolveColor(value) {
    const probeEl = document.createElement("span")
    probeEl.style.color = value
    document.body.appendChild(probeEl)
    const color = getComputedStyle(probeEl).color
    probeEl.remove()
    return color
}

export function inScheme(scheme, resolve) {
    const rootStyle = document.documentElement.style
    const shownScheme = rootStyle.colorScheme

    rootStyle.colorScheme = scheme
    const result = resolve()
    rootStyle.colorScheme = shownScheme
    return result
}

export function schemeColorsOf(value) {
    const [, colors] = value.match(LIGHT_DARK) ?? []
    const parts =
        colors === undefined ? [] : splitOutsideParentheses(colors, ",")

    return parts.length === SCHEMES.length ? parts : null
}

export function withSchemeColor(value, scheme, color) {
    const colors = schemeColorsOf(value)
    if (!colors) {
        return color
    }

    colors[SCHEMES.indexOf(scheme)] = color
    return `light-dark(${colors.join(", ")})`
}
