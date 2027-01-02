import { closeOpenContextMenu } from "./alpine/components/context-menu.js"
import {
    clearSelectedFaceRow,
    closeOpenFaceCombobox,
} from "./alpine/components/face-combobox.js"
import {
    closeChoiceDialog,
    isChoiceDialogOpen,
} from "./common/choice-dialog.js"
import { escapeEdit, hasHeldEdit, isCropToolOpen } from "./common/edit-keys.js"
import { markFailedImages } from "./common/failed-images.js"
import {
    closeOpenBackgroundTasksPanel,
    closeOpenSnackbarList,
} from "./common/footer-panels.js"
import {
    closeModal,
    getActiveModalHost,
    isModalActiveOrOpening,
    ModalHost,
} from "./common/modal.js"
import { keysOf } from "./common/shortcut-keys.js"
import { pressedShortcut, Shortcut } from "./common/shortcuts.js"
import { pressUndoOnShow } from "./common/snackbar.js"
import { isTextEditingTarget } from "./common/text-editing.js"
import { markShownTheme } from "./common/theme-menus.js"
import { chooseTheme } from "./common/theme.js"
import { Const } from "./constants.js"
import { closeMapPanel, isMapPanelOpen } from "./map/map-panel.js"
import { closeOpenDetailPicker } from "./search-results/detail-picker.js"
import {
    closeDeleteQuestion,
    leaveCompare,
} from "./search-results/detail-versions.js"
import { closeOpenSearchPanel } from "./search-results/search-panel.js"

markFailedImages()
markShownTheme()

let didPressUndo = false

document.addEventListener("click", (event) => {
    const optionEl = event.target.closest?.("[data-app-theme]")
    if (optionEl) {
        chooseTheme(optionEl.dataset.appTheme)
        markShownTheme()
    }
})

document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
        if (isInOpenSelectPicker(event.target)) {
            return
        }

        // The browser itself leaves fullscreen on this press, which must not
        // close Asset detail too
        if (document.fullscreenElement) {
            return
        }

        if (closeOpenFaceCombobox()) {
            event.preventDefault()
            return
        }

        if (
            closeOpenContextMenu({ reason: "Escape", returnFocus: true }) ||
            closeOpenSnackbarList() ||
            closeOpenBackgroundTasksPanel() ||
            closeOpenSearchPanel() ||
            (getActiveModalHost() === ModalHost.assetDetail &&
                (closeChoiceDialog() ||
                    closeOpenDetailPicker() ||
                    closeDeleteQuestion() ||
                    escapeEdit() ||
                    clearSelectedFaceRow() ||
                    leaveCompare())) ||
            closeModal() ||
            closeMapPanel()
        ) {
            event.preventDefault()
        }
        return
    }

    if (
        pressedShortcut(event, [Shortcut.selectAll]) &&
        !isTextEditingTarget(event.target) &&
        !isSomethingOpen()
    ) {
        const request = new CustomEvent(Const.events.selectAllRequested, {
            cancelable: true,
            detail: { repeat: event.repeat },
        })
        document.body.dispatchEvent(request)

        if (request.defaultPrevented) {
            event.preventDefault()
        }
        return
    }

    if (
        pressedShortcut(event, [Shortcut.undoChange]) &&
        !isTextEditingTarget(event.target) &&
        !isModalActiveOrOpening() &&
        !event.defaultPrevented
    ) {
        if (!event.repeat) {
            didPressUndo = pressUndoOnShow()
        }
        if (didPressUndo) {
            event.preventDefault()
        }
        return
    }

    if (
        getActiveModalHost() !== ModalHost.assetDetail ||
        isTextEditingTarget(event.target) ||
        isChoiceDialogOpen() ||
        event.defaultPrevented
    ) {
        return
    }

    const id = pressedShortcut(event, DETAIL_SHORTCUTS)
    if (id) {
        if (!isTakenByFocus(event)) {
            runDetailShortcut(id, event)
        }
    } else if (
        hasHeldEdit() &&
        event.key === "Enter" &&
        !event.repeat &&
        !event.target?.closest?.(CONTROL)
    ) {
        event.preventDefault()
        announce(Const.events.editDone)
    }
})

const STEP_EVENTS = {
    [Shortcut.previousAsset]: Const.events.showPrevious,
    [Shortcut.nextAsset]: Const.events.showNext,
    [Shortcut.previousInStack]: Const.events.showPreviousInStack,
    [Shortcut.nextInStack]: Const.events.showNextInStack,
}

const DETAIL_SHORTCUTS = [
    ...Object.keys(STEP_EVENTS),
    Shortcut.play,
    Shortcut.detailPanel,
    Shortcut.faceHighlights,
    Shortcut.fullscreen,
    Shortcut.showOriginal,
    Shortcut.editPanel,
    Shortcut.cropTool,
    Shortcut.undo,
    Shortcut.redo,
    Shortcut.cropGuide,
]

const DETAIL_EVENTS = {
    [Shortcut.detailPanel]: Const.events.toggleDetailPanel,
    [Shortcut.faceHighlights]: Const.events.toggleFaceHighlights,
    [Shortcut.fullscreen]: Const.events.toggleFullscreen,
    [Shortcut.editPanel]: Const.events.toggleEditPanel,
    [Shortcut.cropTool]: Const.events.toggleCropTool,
    [Shortcut.undo]: Const.events.undoEdit,
    [Shortcut.redo]: Const.events.redoEdit,
    [Shortcut.cropGuide]: Const.events.cycleCropGuide,
}

const CONTROL = "button, a, summary, [role='button']"

const PLAYER_KEYS = new Set([
    "space",
    "k",
    "j",
    "l",
    "arrowup",
    "arrowdown",
    "<",
    ">",
    "?",
])
const ARROWS = new Set(["arrowleft", "arrowright", "arrowup", "arrowdown"])

function isTakenByFocus(event) {
    const keys = keysOf(event)
    const target = event.target
    return (
        (isInPlayer(target) && PLAYER_KEYS.has(keys)) ||
        (ARROWS.has(keys?.replace(/^shift /, "")) &&
            (isPlayerSlider(target) ||
                isDetailDivider(target) ||
                isInDetailFields(target) ||
                isInEditTools(target))) ||
        (keys === "space" &&
            (isInDetailPanel(target) ||
                isInEditTools(target) ||
                isInVersionBar(target))) ||
        (keys === "enter" && Boolean(target?.closest?.(CONTROL)))
    )
}

let showOriginalCode = null

function runDetailShortcut(id, event) {
    if (id === Shortcut.cropGuide && !isCropToolOpen()) {
        return
    }

    event.preventDefault()
    if (id in STEP_EVENTS) {
        announce(STEP_EVENTS[id])
        return
    }
    if (event.repeat) {
        return
    }
    if (id === Shortcut.play) {
        announce(Const.events.togglePlayback)
    } else if (id === Shortcut.showOriginal) {
        // Not `event.key`, which differs at the release if a modifier changed
        // meanwhile, and would leave the original showing
        showOriginalCode = event.code
        announceShowOriginal(true)
    } else {
        announce(DETAIL_EVENTS[id])
    }
}

function announce(eventName) {
    document.body.dispatchEvent(new CustomEvent(eventName))
}

document.addEventListener("keyup", (event) => {
    if (showOriginalCode !== null && event.code === showOriginalCode) {
        showOriginalCode = null
        announceShowOriginal(false)
    }
})

function announceShowOriginal(held) {
    document.body.dispatchEvent(
        new CustomEvent(Const.events.showOriginalHeld, { detail: { held } }),
    )
}

function isSomethingOpen() {
    return (
        isModalActiveOrOpening() ||
        isMapPanelOpen() ||
        document.querySelector(":popover-open:not(#snackbar)") !== null
    )
}

// `matches` throws on a pseudo-class that the browser does not know
const supportsOpenPseudoClass = CSS.supports("selector(:open)")

// Unlike a native select, one with `appearance: base-select` lets the Escape
// that closes its picker bubble, which would close the dialog around it too
function isInOpenSelectPicker(target) {
    return Boolean(
        supportsOpenPseudoClass &&
        target?.closest?.("select")?.matches(":open"),
    )
}

function isInPlayer(target) {
    return Boolean(target?.closest?.("media-controller"))
}

function isPlayerSlider(target) {
    return Boolean(target?.closest?.("media-time-range, media-volume-range"))
}

function isInDetailPanel(target) {
    return Boolean(target?.closest?.("#detailPanel, #detailPanelDivider"))
}

function isInVersionBar(target) {
    return Boolean(target?.closest?.("#versionBar"))
}

function isDetailDivider(target) {
    return Boolean(target?.closest?.("#detailPanelDivider"))
}

function isInDetailFields(target) {
    return Boolean(target?.closest?.("#detailPanelFields .field"))
}

function isInEditTools(target) {
    return Boolean(
        target?.closest?.(
            "#editPanel, #editPanelDivider, #editSplit, #versionSplit, #cropLayer, #editBar",
        ),
    )
}
