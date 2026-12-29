const COLOR = /#[0-9a-f]{3,8}\b|\brgba?\(|\bhsla?\((?!from\b)/i
const RELATIVE_URL = /url\((?!["']?(?:\/|data:|#))/
const LENGTH = /(?<![\w.-])(?!0(?:px|rem))\d*\.?\d+(?:px|rem)\b/

const literals = (colorProperties) => [
    {
        [colorProperties]: [COLOR],
        "/.*/": [RELATIVE_URL],
        "/^(padding|margin|inset)(-|$)|^(row-|column-)?gap$/": [LENGTH],
        "/^border(-\\w+)*-radius$/": [LENGTH],
        "font-size": [LENGTH],
        // 900 stays allowed: Font Awesome's solid face has no other weight. So does a range, as @font-face reads no token
        "font-weight": [/^([1-8]\d\d|bold)(?! \d)/],
        outline: [/^(none|0)$/],
    },
    {
        message: (property, value) =>
            `"${property}: ${value}" is not allowed: use a token of core.css, an absolute URL and the shared focus ring (docs/ui/themes.md)`,
    },
]

export default {
    ignoreFiles: [
        "altitude/static/css/{flatpickr,leaflet,font-awesome.min}.css",
        "altitude/static/css/{pages/setup,htmx/setup_form}.css",
    ],
    reportDescriptionlessDisables: true,
    reportNeedlessDisables: true,
    rules: {
        "color-named": "never",
        "declaration-property-value-disallowed-list": literals("/.+/"),
        "selector-disallowed-list": [
            ["/\\[data-theme/"],
            {
                message:
                    "Follow the theme through a token or light-dark(): data-theme is missing until someone chooses a theme",
            },
        ],
        "selector-nested-pattern": [
            "^&[:\\[]",
            {
                message:
                    "Give a descendant a rule of its own: the design tweaks panel cannot match a nested one",
            },
        ],
    },
    overrides: [
        {
            files: [
                "altitude/static/css/core.css",
                "altitude/static/css/looks/*.css",
            ],
            rules: {
                "declaration-property-value-disallowed-list":
                    literals("/^(?!--)/"),
            },
        },
        {
            files: ["altitude/static/css/looks/*.css"],
            rules: {
                "property-allowed-list": [
                    ["/^--/"],
                    {
                        message:
                            "A look sets tokens only: make the rule that needs it read a token of core.css (docs/ui/themes.md)",
                    },
                ],
                "selector-disallowed-list": [
                    ['/^(?!:root:not\\(\\[data-theme="light"\\]\\)$)/'],
                    {
                        message:
                            'A look is one :root:not([data-theme="light"]) block of tokens, as every look shares one light theme (docs/ui/themes.md)',
                    },
                ],
            },
        },
    ],
}
