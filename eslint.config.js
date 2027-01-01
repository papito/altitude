import js from "@eslint/js"
import importPlugin from "eslint-plugin-import"
import prettierRecommended from "eslint-plugin-prettier/recommended"
import globals from "globals"

const language = { ecmaVersion: 2023, sourceType: "module" }

const settings = {
    "import/resolver": {
        node: {
            extensions: [".js"],
        },
    },
}

const HTTP_CLIENT = {
    selector:
        ":matches(CallExpression[callee.name='fetch'], CallExpression[callee.object.name='window'][callee.property.name='fetch'])",
    message:
        "Send it through js/http/client.js: a raw fetch() misses the login redirect.",
}

const ALPINE = [
    {
        selector:
            "CallExpression[callee.object.name='Alpine'][callee.property.name='initTree']",
        message:
            "Alpine's mutation observer initializes new markup, and a second init doubles every listener.",
    },
    {
        selector:
            "CallExpression[callee.object.name='Alpine'][callee.property.name='store'] > Literal.arguments:first-child",
        message: "Name the store by Const.state or Const.context.",
    },
]

const DOM = ["document", "window", "Alpine", "htmx", "HTMLElement", "Element"]

const rules = {
    "prettier/prettier": ["error", { endOfLine: "auto" }],
    "no-unused-vars": [
        "error",
        { argsIgnorePattern: "^_", caughtErrors: "none" },
    ],
    "import/extensions": ["error", "ignorePackages", { js: "always" }],
    "import/no-unresolved": ["error", { ignore: ["^https://"] }],
    "import/no-cycle": "error",
    "max-len": ["warn", { code: 160, ignoreComments: true, ignoreUrls: true }],
    semi: ["error", "never"],
    "no-restricted-syntax": ["error", HTTP_CLIENT, ...ALPINE],
}

export default [
    {
        ignores: ["altitude/static/js/lib/**", "altitude/static/js/out/**"],
    },
    js.configs.recommended,
    importPlugin.flatConfigs.recommended,
    prettierRecommended,
    {
        files: ["altitude/static/js/**/*.js"],
        ignores: ["altitude/static/js/**/*-worker.js"],
        languageOptions: {
            ...language,
            globals: {
                ...globals.browser,
                htmx: "readonly",
                interact: "readonly",
                L: "readonly",
                Supercluster: "readonly",
                flatpickr: "readonly",
            },
        },
        settings,
        rules,
    },
    {
        files: ["altitude/static/js/**/*-worker.js"],
        languageOptions: {
            ...language,
            globals: {
                ...globals.worker,
                OffscreenCanvas: "readonly",
                Path2D: "readonly",
                requestAnimationFrame: "readonly",
                cancelAnimationFrame: "readonly",
            },
        },
        settings,
        rules,
    },
    {
        files: [
            "altitude/static/js/common/content-urls.js",
            "altitude/static/js/edit/edit-stage.js",
        ],
        rules: { "no-restricted-syntax": ["error", ...ALPINE] },
    },
    {
        files: [
            "altitude/static/js/alpine/components/curation-{input,read-ahead,stage,writes}.js",
            "altitude/static/js/alpine/components/duplicate-sets.js",
            "altitude/static/js/alpine/components/library-history-{days,filter}.js",
            "altitude/static/js/assets/recent-destinations.js",
            "altitude/static/js/common/{folder-filter,histogram,same-version,shortcut-keys}.js",
            "altitude/static/js/edit/{adjust,edit-session,geometry,recipe,tone}.js",
            "altitude/static/js/migration/status-view.js",
            "altitude/static/js/search-results/{metadata-fields,row-refresh,stack-walk,visible-area}.js",
            "altitude/static/js/assets/after-change.js",
            "altitude/static/js/stores/background-tasks.js",
        ],
        rules: {
            "no-restricted-globals": [
                "error",
                ...DOM.map((name) => ({
                    name,
                    message:
                        "The tests run this module under Node, with no DOM.",
                })),
            ],
        },
    },
]
