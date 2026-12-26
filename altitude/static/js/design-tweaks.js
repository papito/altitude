import {
    DEFAULT_WIDTH_SHARE,
    explorerShare,
    hasExplorerDock,
    setExplorerShare,
} from "./common/explorer-dock.js"
import { Const } from "./constants.js"
import { createTokenTweaks } from "./lib/tokentweak.js"

const EXPLORER_DEFAULT = DEFAULT_WIDTH_SHARE

createTokenTweaks({
    storageKey: Const.localStore.designTweaks,
    hostId: "designTweaks",
    stylesheet: "/assets/",
    shortcut: "Ctrl+Alt+T",
    sources: "/style-guide/scan.json",
    sections: [
        { id: "theme", title: "Theme colors", match: /^--theme-/ },
        {
            id: "status",
            title: "Status, shadow, channels and Custom fields",
            match: /^--(?:(?:success|warning|error|info)-.+|shadow-color|histogram-(?:red|green|blue)|custom-field-(?!dot-).+)$/,
        },
        { id: "derived", title: "Derived", kinds: ["color"] },
        {
            id: "typography",
            title: "Typography",
            kinds: ["font", "typography"],
        },
        {
            id: "scale",
            title: "Scale",
            match: (token) => token.scaleRole === "step",
        },
        {
            id: "roles",
            title: "Roles",
            match: (token) => token.scaleRole === "role",
        },
        { id: "sizes", title: "Sizes", kinds: ["length"] },
        {
            id: "borders",
            title: "Borders and shadows",
            kinds: ["border", "shadow"],
        },
        { id: "panels", title: "Panels" },
    ],
    scale: { steps: /^--space-\d+$/ },
    typeScale: {
        steps: [
            "--font-size-xs",
            "--font-size-small",
            "--font-size-base",
            "--font-size-medium",
            "--font-size-large",
            "--font-size-xl",
            "--font-size-display",
        ],
        base: "--font-size-base",
    },
    scopedTokens: [
        {
            name: "--preview-box",
            selector: "#assets",
            default: "200px",
            control: { min: 40, max: 600, step: 10 },
            section: "panels",
            exportLabel: "Const.AssetView.PREVIEW_BOX_PIXELS",
        },
        {
            name: "--face-box",
            selector: "#people",
            default: "80px",
            control: { min: 40, max: 600, step: 10 },
            section: "panels",
            exportLabel: "FaceDetectionService.faceDetectionBoxPx",
        },
    ],
    extraControls: [
        {
            id: "explorer",
            label: "Explorer size",
            section: "panels",
            min: 10,
            max: 70,
            step: 1,
            unit: "%",
            default: EXPLORER_DEFAULT,
            get: explorerShare,
            set: setExplorerShare,
            available: hasExplorerDock,
            unavailableNote: "Set on the main page, where the explorer is",
            exportLabel:
                "the explorer's share of the width or the height on its Dock side (js/common/explorer-dock.js)",
            describe: (value, defaultValue) =>
                `An explorer share of ${value}% of its axis instead of ${defaultValue}%`,
        },
    ],
    exports: { fileName: "core.css" },
}).catch((error) =>
    console.error("The design tweaks panel did not start", error),
)
