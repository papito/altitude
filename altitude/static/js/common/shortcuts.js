import { keysText, shortcutOf } from "./shortcut-keys.js"

export const Shortcut = Object.freeze({
    selectAll: "select-all",
    undoChange: "undo-change",
    previousAsset: "previous-asset",
    nextAsset: "next-asset",
    play: "play",
    detailPanel: "detail-panel",
    faceHighlights: "face-highlights",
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

export function pressedShortcut(event, ids) {
    return shortcutOf(event, ids, bindings)
}

export function shortcutText(id) {
    return keysText(bindings[id]?.[0] ?? "")
}
