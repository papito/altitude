/**
 * Document-level keys and the nav's theme switch, on every page. The switch's click is delegated, so a
 * nav reload needs no rebinding and a page without Alpine has the switch too.
 *
 * Escape closes one thing per press, wherever focus is, and is consumed, so the browser's own Escape
 * for popovers and menus never runs a second time. The order: in fullscreen the key is the browser's;
 * an open People combobox listbox; an open context menu (focus back on its trigger); the
 * snackbar's list or the Background tasks panel (focus back on its opener); the advanced search panel; in
 * Asset detail, its unsaved-changes warning, then the Edit panel's own Escape, then the selected People
 * row; the active modal or popover dialog; the map's crowded-pin panel. An open select picker keeps its Escape, and the
 * filter comboboxes and the date fields' calendars consume theirs before it gets here.
 *
 * The other keys are the account's (`common/shortcuts.js`). Select all is the button beside the results'
 * total, and clears the Exclusions when there are any; with everything selected already, and while held,
 * it does nothing more. It is the browser's in a text field, with a dialog, a menu or a panel open over
 * the page, and where the page has nothing to select: no such button (the results of a description, an
 * account with no Batch op, a page with no grid) or no match. The page's listener tells, by cancelling the
 * event that asks for it (`listeners/assets.js`), so this module reads no store that a page may not have.
 *
 * Undo presses the Undo of the message on show, never another action, and only once while held. The key is left
 * to the browser in a text field, with a dialog, Asset detail or Curation open, and with no Undo on show, as on a
 * page without the snackbar. It works beside an open menu or panel, where the message still shows.
 *
 * In Asset detail, outside text fields and while its unsaved-changes warning is closed: its shortcuts and
 * the Edit panel's, the Crop tool's while it is open. A focused control keeps the keys it takes itself:
 * those it cancels, and those `isTakenByFocus` names. Previous and next asset repeat while held, the
 * others ignore repeats; holding Show original shows an edited asset's original until the key is
 * released. Enter is Done while changes are held, unless on a control. The Edit panel's state is read through `common/edit-keys.js`, so this module
 * imports no edit module.
 */
import { closeOpenContextMenu } from "./alpine/components/context-menu.js"
import {
    clearSelectedFaceRow,
    closeOpenFaceCombobox,
} from "./alpine/components/face-combobox.js"
import {
    closeLeaveDialog,
    escapeEdit,
    hasHeldEdit,
    isCropToolOpen,
    isLeaveDialogOpen,
} from "./common/edit-keys.js"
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
import { toggleTheme } from "./common/theme.js"
import { Const } from "./constants.js"
import { closeMapPanel, isMapPanelOpen } from "./map/map-panel.js"
import { closeOpenSearchPanel } from "./search-results/search-panel.js"

markFailedImages()

// Whether the last press of the Undo shortcut found an Undo: its repeats are kept from the browser too
let didPressUndo = false

document.addEventListener("click", (event) => {
    if (event.target.closest?.("[data-app-theme-switch]")) {
        toggleTheme()
    }
})

document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
        if (isInOpenSelectPicker(event.target)) {
            return
        }

        // The browser leaves fullscreen on its own (Chrome never delivers the key); Asset detail
        // stays for a second Escape
        if (document.fullscreenElement) {
            return
        }

        // Ahead of `closeModal`, which would take Asset detail with it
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
                (closeLeaveDialog() ||
                    escapeEdit() ||
                    clearSelectedFaceRow())) ||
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
        isLeaveDialogOpen() ||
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
        // Done, unless a control takes the key
        event.preventDefault()
        announce(Const.events.editDone)
    }
})

const DETAIL_SHORTCUTS = [
    Shortcut.previousAsset,
    Shortcut.nextAsset,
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
    Shortcut.cropOrientation,
]

// What each shortcut of Asset detail announces; Play or pause, Show original and the steps between assets
// are `runDetailShortcut`'s own
const DETAIL_EVENTS = {
    [Shortcut.detailPanel]: Const.events.toggleDetailPanel,
    [Shortcut.faceHighlights]: Const.events.toggleFaceHighlights,
    [Shortcut.fullscreen]: Const.events.toggleFullscreen,
    [Shortcut.editPanel]: Const.events.toggleEditPanel,
    [Shortcut.cropTool]: Const.events.toggleCropTool,
    [Shortcut.undo]: Const.events.undoEdit,
    [Shortcut.redo]: Const.events.redoEdit,
    [Shortcut.cropGuide]: Const.events.cycleCropGuide,
    [Shortcut.cropOrientation]: Const.events.swapCropAspect,
}

const CONTROL = "button, a, summary, [role='button']"

// The video player's own keys while it has the focus. P is not among them: it shows the Face highlights
// there too.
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

/**
 * Whether the focused control takes a press it does not cancel: the player its own keys, its sliders,
 * the Detail panel's divider, its Fields and the Edit panel's tools the arrows, with Shift too (the crop's
 * step of 10), the Detail panel and the Edit panel's tools Space, a button or a link Enter. Space on Asset detail's toolbar is still
 * Play or pause.
 */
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
            (isInDetailPanel(target) || isInEditTools(target))) ||
        (keys === "enter" && Boolean(target?.closest?.(CONTROL)))
    )
}

// The physical key that holds Show original, whose release ends it
let showOriginalCode = null

function runDetailShortcut(id, event) {
    if (
        (id === Shortcut.cropGuide || id === Shortcut.cropOrientation) &&
        !isCropToolOpen()
    ) {
        return
    }

    // Also keeps a key such as Space from pressing the focused toolbar control (focus is trapped in the detail)
    event.preventDefault()
    if (id === Shortcut.previousAsset || id === Shortcut.nextAsset) {
        announce(
            id === Shortcut.previousAsset
                ? Const.events.showPrevious
                : Const.events.showNext,
        )
        return
    }
    if (event.repeat) {
        return
    }
    if (id === Shortcut.play) {
        // On an image it does nothing
        announce(Const.events.togglePlayback)
    } else if (id === Shortcut.showOriginal) {
        showOriginalCode = event.code
        announceShowOriginal(true)
    } else {
        announce(DETAIL_EVENTS[id])
    }
}

function announce(eventName) {
    document.body.dispatchEvent(new CustomEvent(eventName))
}

// The release ends Show original wherever focus is and whatever modifier is held by then, so a key
// held into a field, or let go after Ctrl was pressed, never sticks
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

/**
 * Whether a dialog, a menu or a panel is open over the page. Every menu, panel and combobox's listbox is
 * a popover. So is the snackbar, but it leaves the page its keys
 */
function isSomethingOpen() {
    return (
        isModalActiveOrOpening() ||
        isMapPanelOpen() ||
        document.querySelector(":popover-open:not(#snackbar)") !== null
    )
}

// `matches` throws on `:open` in a browser that does not know the pseudo-class
const supportsOpenPseudoClass = CSS.supports("selector(:open)")

/**
 * A customizable select's open picker (`appearance: base-select`) lets Escape bubble to the document,
 * unlike a native select; the picker closes itself and the dialog holding it must stay open.
 */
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

function isDetailDivider(target) {
    return Boolean(target?.closest?.("#detailPanelDivider"))
}

function isInDetailFields(target) {
    return Boolean(target?.closest?.("#detailPanelFields"))
}

/** Edit controls that take the arrows and Space themselves (`#editSplitHandle` is Before/after's divider) */
function isInEditTools(target) {
    return Boolean(
        target?.closest?.(
            "#editPanel, #editPanelDivider, #editSplitHandle, #cropLayer, #editBar",
        ),
    )
}
