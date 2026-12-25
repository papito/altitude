/**
 * The account's keyboard shortcuts on this page, as `includes/html_common` writes them (`#shortcutKeys`): each
 * shortcut's live keys by its ID, its own keys first, then a default's alias. A page without them (the login)
 * has none. The IDs are the registry's, `models/Shortcuts.scala`.
 */
import { keysText, shortcutOf } from "./shortcut-keys.js"

export const Shortcut = Object.freeze({
    selectAll: "select-all",
    undoChange: "undo-change",
    previousAsset: "previous-asset",
    nextAsset: "next-asset",
    play: "play",
    detailPanel: "detail-panel",
    faceHighlights: "face-highlights",
    stackMembers: "stack-members",
    fullscreen: "fullscreen",
    showOriginal: "show-original",
    editPanel: "edit-panel",
    cropTool: "crop-tool",
    undo: "undo",
    redo: "redo",
    cropGuide: "crop-guide",
    cropOrientation: "crop-orientation",
    keepLeft: "keep-left",
    keepRight: "keep-right",
    recycleLeft: "recycle-left",
    recycleRight: "recycle-right",
    pin: "pin",
    resolve: "resolve",
    keepAll: "keep-all",
    stackSet: "stack-set",
    recycleBundle: "recycle-bundle",
    histogram: "histogram",
    loupe: "loupe",
    loupeUp: "loupe-up",
    loupeDown: "loupe-down",
    curationUndo: "curation-undo",
    nextSequence: "next-sequence",
    previousSequence: "previous-sequence",
    sequenceRail: "sequence-rail",
})

const bindings = JSON.parse(
    document.getElementById("shortcutKeys")?.textContent || "{}",
)

/** Which of `ids` the key press is, or null (`shortcutOf`) */
export function pressedShortcut(event, ids) {
    return shortcutOf(event, ids, bindings)
}

/** The shortcut's keys as a hint writes them: "Ctrl/Cmd+Z" */
export function shortcutText(id) {
    return keysText(bindings[id]?.[0] ?? "")
}
