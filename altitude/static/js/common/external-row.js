/**
 * The marker of a row in the folder tree whose folder mirrors a directory on the server. Every folder of an External folder has
 * the eye over its folder glyph, slashed while the directory is unavailable (`.external-icon` in `core.css`, the one look of an
 * External folder wherever it has a folder glyph). The top folder's name is followed by what the External folder is doing, written
 * by its stylesheet from an attribute, as " (triage)" is: the dialogs and snackbars read the name element's text. A row ends
 * with the same for a screen reader, which the glyph says nothing to.
 */
import { Const } from "../constants.js"

// `ExternalFolderStatus` as the tree's JSON names it. One that is available is doing nothing that a row would say
const WORDS = {
    scanning: "scanning now",
    paused: "paused",
    unavailable: "unavailable",
    on_hold: "on hold",
}

export const isScanning = (status) => status === "scanning"
export const isPaused = (status) => status === "paused"
export const isUnavailable = (status) => status === "unavailable"

/** The classes that mark a folder glyph */
export function externalIconClasses(status) {
    return isUnavailable(status)
        ? ["external-icon", "unavailable"]
        : ["external-icon"]
}

/** `status` is the External folder's; `folder` has one of its own where it is the top folder */
export function markExternalRow({ folder, nodeEl, status }) {
    const [controlsEl] = nodeEl.children
    const cells = [...controlsEl.children]
    const nameEl = cells.find((el) => el.id === `folderName-${folder.id}`)
    const [iconEl] = cells.find(
        (el) => el.id === `expand-folder-children-${folder.id}`,
    ).children
    const words = folder.externalFolderStatus ? WORDS[status] : undefined

    nodeEl.setAttribute(Const.attributes.isExternal, "true")
    iconEl.classList.add(...externalIconClasses(status))
    if (words) {
        nameEl.setAttribute(Const.attributes.externalState, words)
    }

    const textEl = document.createElement("span")
    textEl.className = "visually-hidden"
    textEl.textContent = words
        ? `, External folder, ${words}`
        : ", External folder"
    controlsEl.appendChild(textEl)
}
