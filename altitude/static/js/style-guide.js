import { showErrorSnackBar, showSuccessSnackBar } from "./common/snackbar.js"
import { asFontFamily, isFontAvailable } from "./common/font-availability.js"
import {
    applyTheme,
    chooseTheme,
    inTheme,
    rememberedTheme,
    resolveColor,
    THEMES,
    themeColorsOf,
    withThemeColor,
} from "./common/theme.js"
import {
    groupOf,
    kindOf,
    OTHER_KIND,
    paletteGroupOf,
    referencedNamesOf,
    TOKEN_REFERENCE,
} from "./common/token-kinds.js"
import { Const } from "./constants.js"
import { Alpine } from "./lib/alpine.esm.min.js"

const DUPLICATE_KINDS = ["color", "border", "shadow", "font"]
const COLOR_KINDS = ["color", "border", "shadow"]

const HEX_COLOR = /#(?:[0-9a-f]{8}|[0-9a-f]{6}|[0-9a-f]{3,4})(?![\w-])/i
const CHANNEL_FUNCTIONS = "rgba?|hsla?|hwb|lab|lch|oklab|oklch|color"
const LITERAL_COLOR_FUNCTION = new RegExp(
    `(?<![\\w-])(?:${CHANNEL_FUNCTIONS})\\((?!\\s*from\\b)`,
    "i",
)
const WORD = /(?<![\w-])[a-z][\w-]*/gi
const NOT_A_NAMED_COLOR =
    /^(?:currentcolor|inherit|initial|unset|revert|revert-layer)$/i
const QUOTED_TEXT = /"[^"]*"|'[^']*'/g
const COLOR_FUNCTION = new RegExp(
    `(?<![\\w-])(?:${CHANNEL_FUNCTIONS}|color-mix|light-dark)\\(`,
    "i",
)

const ALPHA_SLIDER_TOKEN = "--scrim-color"
const ALPHA_REPLACEMENT = /^(rgb|hsl)\(from (.+) (r g b|h s l) \/ [\d.]+\)$/

const SPECIMEN_HOSTS = {
    general: {
        host: "modalContainer",
        title: "modalTitle",
        content: "modalContent",
    },
    popover: {
        host: "popoverDialog",
        title: "popoverTitle",
        content: "popoverContent",
    },
}

Alpine.data("styleGuide", styleGuide)

function styleGuide() {
    const scan = JSON.parse(
        document.getElementById("styleGuideScan").textContent,
    )
    const theme = rememberedTheme()
    applyTheme(theme)
    const rootTokens = resolveRootTokens(scan)
    const rootValues = new Map(
        rootTokens.map(({ name, resolved }) => [name, resolved]),
    )

    return {
        theme,
        rootTokens,
        scopedTokens: scan.scopedTokens,
        runtimeTokens: scan.runtimeTokens,
        fontInput: "",
        init() {
            drawDialogSpecimens(this.$root)
            document.body.addEventListener(
                Const.events.themeChanged,
                ({ detail }) => this.followTheme(detail.theme),
            )
        },

        isTheme(theme) {
            return this.theme === theme
        },

        setTheme(theme) {
            chooseTheme(theme)
        },

        followTheme(theme) {
            this.theme = theme
            this.rootTokens = resolveRootTokens(scan)
        },

        tokensOf(kinds, group = "") {
            return kinds
                .split(" ")
                .flatMap((kind) =>
                    this.rootTokens.filter(
                        (token) =>
                            token.kind === kind &&
                            (group === "" || token.group === group),
                    ),
                )
        },

        referencesOf(name) {
            return referencesOf(scan, name)
        },

        overrideNote(name) {
            return rootValues.has(name)
                ? `Overrides the :root value ${rootValues.get(name)}`
                : ""
        },

        copyReference(name) {
            copy(`var(${name})`)
        },

        copyValue(token) {
            copy(this.currentValue(token))
        },

        alphaOf(token) {
            return token.draggedAlpha ?? token.alpha
        },

        currentValue(token) {
            return token.draggedValue ?? token.value
        },

        setAlpha(token, alpha) {
            token.draggedAlpha = alpha
            token.draggedValue =
                alpha === token.alpha
                    ? token.value
                    : withAlpha(token.value, alpha, this.theme)
            document.documentElement.style.setProperty(
                token.name,
                token.draggedValue,
            )
        },

        get fontFamily() {
            const value = this.fontInput.trim()
            return value === "" ? "" : asFontFamily(value)
        },

        get isFontMissing() {
            return this.fontFamily !== "" && !isFontAvailable(this.fontFamily)
        },

        get fontStatus() {
            if (this.fontFamily === "") {
                return "Type a font family to preview it."
            }
            return this.isFontMissing
                ? "Not available in this browser: shown in the fallback font."
                : "Available in this browser."
        },
    }
}

function referencesOf(scan, name) {
    return scan.references[name] ?? 0
}

function copy(text) {
    navigator.clipboard.writeText(text).then(
        () => showSuccessSnackBar(`Copied ${text}`),
        () => showErrorSnackBar(`Could not copy ${text}`),
    )
}

function usageLabel(references) {
    if (references === 0) {
        return "Unused"
    }
    return references === 1 ? "1 reference" : `${references} references`
}

function alphaOfColor(color) {
    const [, alpha = 1] = color.match(/(?:\/|^rgba\(.*,)\s*([\d.]+)\)$/) ?? []
    return Number(alpha)
}

function withAlpha(value, alpha, theme) {
    const colors = themeColorsOf(value)
    const color = colors ? colors[THEMES.indexOf(theme)] : value
    return withThemeColor(value, theme, withColorAlpha(color, alpha))
}

function withColorAlpha(color, alpha) {
    const [, fn = "hsl", base = color, channels = "h s l"] =
        color.match(ALPHA_REPLACEMENT) ?? []
    return `${fn}(from ${base} ${channels} / ${alpha})`
}

function resolveRootTokens(scan) {
    const rootEl = document.documentElement
    const rootStyle = getComputedStyle(rootEl)
    const declarations = new Map(
        scan.rootTokens.map(({ name, value }) => [
            name,
            rootEl.style.getPropertyValue(name).trim() || value,
        ]),
    )
    const colorSources = colorSourcesOf(declarations)

    const tokens = scan.rootTokens.map(({ name, note }) => {
        const declaration = declarations.get(name)
        const resolved = rootStyle.getPropertyValue(name).trim()
        const {
            kind,
            sampleProperties,
            sampleText = "",
        } = resolved ? kindOf(name, resolved) : OTHER_KIND
        const referencedNames = referencedNamesOf(declaration)
        const references = referencesOf(scan, name)
        const isColor = kind === "color"

        return {
            name,
            note,
            value: resolved && referencedNames.length ? declaration : resolved,
            resolved,
            kind,
            group: groupOf(name, kind, referencedNames),
            derivedFrom: referencedNames.length
                ? `From ${referencedNames.join(", ")}`
                : "",
            isOffPalette:
                COLOR_KINDS.includes(kind) &&
                paletteGroupOf(name) === "derived" &&
                holdsColorLiteral(ownPartOf(declaration)),
            identity: resolved,
            colorSources: colorSources.get(name).toSorted().join(" "),
            alpha: isColor ? alphaOfColor(resolveColor(resolved)) : undefined,
            hasAlphaSlider: isColor && name === ALPHA_SLIDER_TOKEN,
            draggedAlpha: undefined,
            draggedValue: undefined,
            references,
            usage: usageLabel(references),
            sampleStyle: Object.fromEntries(
                sampleProperties.map((property) => [property, `var(${name})`]),
            ),
            sampleText,
        }
    })

    const colorTokens = tokens.filter(({ kind }) => kind === "color")
    const colorsByTheme = THEMES.map((theme) =>
        inTheme(theme, () =>
            colorTokens.map(({ resolved }) => resolveColor(resolved)),
        ),
    )
    colorTokens.forEach((token, index) => {
        token.identity = colorsByTheme
            .map((colors) => colors[index])
            .join(" | ")
    })

    tokens.forEach((token) => {
        token.duplicates = tokens
            .filter(
                (other) =>
                    other !== token &&
                    DUPLICATE_KINDS.includes(token.kind) &&
                    other.kind === token.kind &&
                    other.identity === token.identity &&
                    (token.colorSources === "" ||
                        other.colorSources !== token.colorSources),
            )
            .map((other) => other.name)
    })

    return tokens
}

function colorSourcesOf(declarations) {
    const sources = new Map()

    const sourcesOf = (name) => {
        if (!sources.has(name)) {
            sources.set(name, [])
            const declaration = declarations.get(name) ?? ""
            const found = holdsColor(ownPartOf(declaration))
                ? [name]
                : referencedNamesOf(declaration).flatMap(sourcesOf)
            sources.set(name, [...new Set(found)])
        }
        return sources.get(name)
    }

    declarations.forEach((_, name) => sourcesOf(name))
    return sources
}

function ownPartOf(declaration) {
    return declaration.replace(TOKEN_REFERENCE, " ")
}

function holdsColorLiteral(text) {
    const unquoted = text.replace(QUOTED_TEXT, " ")

    return (
        HEX_COLOR.test(unquoted) ||
        LITERAL_COLOR_FUNCTION.test(unquoted) ||
        (unquoted.match(WORD) ?? []).some(
            (word) =>
                !NOT_A_NAMED_COLOR.test(word) && CSS.supports("color", word),
        )
    )
}

function holdsColor(text) {
    return COLOR_FUNCTION.test(text) || holdsColorLiteral(text)
}

function drawDialogSpecimens(root) {
    const stylesheets = document.head.querySelectorAll('link[rel="stylesheet"]')

    root.querySelectorAll("[data-app-dialog-specimen]").forEach(
        (specimenEl) => {
            if (specimenEl.shadowRoot) {
                return
            }

            const ids = SPECIMEN_HOSTS[specimenEl.dataset.appSpecimenHost]
            const templateEl = document.querySelector(
                specimenEl.dataset.appDialogSpecimen,
            )
            const dialog = templateEl.content.cloneNode(true)
            const hostEl = document.getElementById(ids.host).cloneNode(true)
            hostEl.removeAttribute("style")
            if (hostEl.hasAttribute("popover")) {
                hostEl.removeAttribute("popover")
                hostEl.setAttribute("open", "")
            }

            const shadow = specimenEl.attachShadow({ mode: "open" })
            const bodyEl = document.createElement("body")
            bodyEl.className = "sg-specimen"
            bodyEl.append(hostEl)
            shadow.append(
                ...[...stylesheets].map((linkEl) => linkEl.cloneNode()),
                bodyEl,
            )

            shadow.getElementById(ids.title).textContent =
                dialog.firstElementChild.dataset.appModalTitle
            shadow.getElementById(ids.content).replaceChildren(dialog)
        },
    )
}
