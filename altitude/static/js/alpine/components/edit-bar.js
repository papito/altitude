import { connectEditView } from "../../edit/edit-panel.js"

const SHOWN = [
    "tool",
    "splitOn",
    "canUndo",
    "canRedo",
    "canSplit",
    "canCancel",
    "canSave",
    "locked",
    "otherChange",
    "heldCount",
    "cropGuide",
    "cropSize",
]

export function editBar() {
    let panel = null

    return {
        ...Object.fromEntries(SHOWN.map((key) => [key, null])),

        init() {
            panel = connectEditView(this)
        },

        destroy() {
            panel?.disconnect()
        },

        sync(snapshot) {
            for (const key of SHOWN) {
                this[key] = snapshot[key]
            }
        },

        heldText() {
            if (this.locked) {
                return this.otherChange ?? "Saving…"
            }
            if (!this.heldCount) {
                return "No edits pending"
            }
            return `${this.heldCount} ${this.heldCount === 1 ? "edit" : "edits"} pending`
        },

        cycleCropGuide() {
            panel?.cycleCropGuide()
        },

        undo() {
            panel?.undo()
        },

        redo() {
            panel?.redo()
        },

        toggleSplit() {
            panel?.toggleSplit()
        },

        cancel() {
            panel?.cancel()
        },

        done() {
            panel?.done()
        },
    }
}
