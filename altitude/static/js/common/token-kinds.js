const BORDER_STYLES =
    /\b(solid|dashed|dotted|double|groove|ridge|inset|outset)\b/

const TYPOGRAPHY_PROPERTIES = [
    [/^--font-size-/, "fontSize"],
    [/^--font-weight-/, "fontWeight"],
    [/^--letter-spacing-/, "letterSpacing"],
    [/^--line-height-/, "lineHeight"],
]
const TYPOGRAPHY_SAMPLE =
    "The quick brown fox jumps over the lazy dog, and the lazy dog sleeps on"

// The order matters, as `CSS.supports` overlaps: a color is also a valid
// border, and lengths with spaces a valid shadow.
export const TOKEN_KINDS = [
    ...TYPOGRAPHY_PROPERTIES.map(([pattern, property]) => ({
        kind: "typography",
        test: (value, name) => pattern.test(name),
        sampleProperties: [property],
        sampleText: TYPOGRAPHY_SAMPLE,
    })),
    {
        kind: "color",
        test: (value) => CSS.supports("color", value),
        sampleProperties: ["backgroundColor"],
    },
    {
        kind: "length",
        test: (value) => CSS.supports("width", value),
        sampleProperties: ["width"],
    },
    {
        kind: "length",
        test: (value) =>
            splitOutsideParentheses(value, " ")
                .filter((part) => part !== "")
                .every((part) => CSS.supports("width", part)),
        sampleProperties: ["padding"],
        sampleText: "Padding",
    },
    {
        kind: "border",
        test: (value) =>
            BORDER_STYLES.test(value) && CSS.supports("border", value),
        sampleProperties: ["border"],
    },
    {
        kind: "shadow",
        test: (value) => CSS.supports("box-shadow", value),
        sampleProperties: ["boxShadow", "textShadow"],
        sampleText: "Shadow",
    },
    {
        kind: "font",
        test: (value) => CSS.supports("font-family", value),
        sampleProperties: ["fontFamily"],
        sampleText: "The quick brown fox jumps over the lazy dog",
    },
]

export const OTHER_KIND = { kind: "other", sampleProperties: [] }

const THEME_COLOR = /^--theme-/
const STANDALONE_COLOR =
    /^--(?:(?:success|warning|error|info)-.+|shadow-color|histogram-(?:red|green|blue)|custom-field-(?!dot-).+)$/
export const SPACING_STEP = /^--space-/

export const TOKEN_REFERENCE = /var\(\s*(--[a-zA-Z][\w-]*)\s*\)/g

export function kindOf(name, value) {
    return TOKEN_KINDS.find(({ test }) => test(value, name)) ?? OTHER_KIND
}

export function groupOf(name, kind, referencedNames) {
    if (kind === "typography") {
        return "typography"
    }
    if (kind !== "length") {
        return paletteGroupOf(name)
    }
    if (SPACING_STEP.test(name)) {
        return "scale"
    }
    return referencedNames.some((referenced) => SPACING_STEP.test(referenced))
        ? "role"
        : "size"
}

export function paletteGroupOf(name) {
    if (THEME_COLOR.test(name)) {
        return "theme"
    }
    if (STANDALONE_COLOR.test(name)) {
        return "status-and-shadow"
    }
    return "derived"
}

export function referencedNamesOf(declaration) {
    const names = Array.from(
        declaration.matchAll(TOKEN_REFERENCE),
        ([, name]) => name,
    )
    return [...new Set(names)]
}

export function splitOutsideParentheses(text, separator) {
    const parts = []
    let depth = 0
    let start = 0

    for (let index = 0; index < text.length; index++) {
        const char = text[index]

        if (char === "(") {
            depth++
        } else if (char === ")") {
            depth--
        } else if (char === separator && depth === 0) {
            parts.push(text.slice(start, index).trim())
            start = index + 1
        }
    }

    parts.push(text.slice(start).trim())
    return parts
}
