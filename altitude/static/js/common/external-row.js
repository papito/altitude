import { Const } from "../constants.js"

const WORDS = {
    scanning: "scanning now",
    paused: "paused",
    unavailable: "unavailable",
    on_hold: "on hold",
}

export const isScanning = (status) => status === "scanning"
export const isPaused = (status) => status === "paused"
export const isUnavailable = (status) => status === "unavailable"

export function externalIconClasses(status) {
    return isUnavailable(status)
        ? ["external-icon", "unavailable"]
        : ["external-icon"]
}

export function markExternalRow({ folder, nodeEl, status }) {
    const [controlsEl] = nodeEl.children
    const cells = [...controlsEl.children]
    const nameEl = cells.find((el) => el.id === `folderName-${folder.id}`)
    const [iconEl] = cells.find(
        (el) => el.id === `expand-folder-children-${folder.id}`,
    ).children
    const words = folder.externalFolderStatus ? WORDS[status] : undefined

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
