import { Const } from "../constants.js"
import { isUnavailable } from "../common/external-row.js"
import { cellsOf, loadedThumbnails } from "./cells.js"
import { keepingGridViewport } from "./page-window.js"

/**
 * FOLDER PATHS
 */

// Record the destination before the next tree read resolves the path.
export function setFolderOf(assetIds, folderId) {
    for (const assetId of assetIds) {
        for (const cellEl of cellsOf(assetId)) {
            cellEl.dataset.folderId = folderId
        }
    }
}

/** Use the latest tree. Cells whose folder is absent keep their previous path. */
export function showFolderPaths(tree) {
    const folders = foldersOf(tree)
    writeScopeEyes(folders)

    // A path row can change the height of a cell above the viewport.
    keepingGridViewport(document.getElementById("assets"), () => {
        for (const thumbnailEl of loadedThumbnails()) {
            const cellEl = thumbnailEl.closest(".cell")
            const folder = folders.get(cellEl.dataset.folderId)
            if (folder) {
                writeRow(cellEl.querySelector(".folderPath"), folder)
                if (cellEl.dataset.isExternal) {
                    writeEyes(cellEl, folder)
                }
            }
        }
    })
}

/** The root has an empty path. Descendants inherit the status of their top External folder. */
export function foldersOf(tree) {
    const folders = new Map()

    const add = (folder, path, statusAbove) => {
        const status = folder.externalFolderStatus ?? statusAbove
        folders.set(folder.id, { path, isAway: isUnavailable(status) })
        folder.children.forEach((child) =>
            add(child, [...path, child.name], status),
        )
    }
    add(tree, [])

    return folders
}

// Match includes/folder_path_row so the separator stays with the name when ancestors are clipped.
function writeRow(rowEl, { path }) {
    const label = path.join(Const.pathSeparator)
    const ancestors = path.slice(0, -1).join(Const.pathSeparator)
    const ancestorsEl = rowEl.querySelector(".ancestors")

    // The names above are compared too: a folder's own name can hold the separator
    if (rowEl.title === label && ancestorsEl.textContent === ancestors) return

    // As text, since a name can hold markup
    rowEl.title = label
    rowEl.querySelector(".spoken").textContent = label
    ancestorsEl.textContent = ancestors
    rowEl.querySelector(".name").textContent = label.slice(ancestors.length)
    rowEl.hidden = path.length === 0
}

// Match UnreadableOriginals. The tree knows directory status only, so keep a missing file marked.
function writeEyes(cellEl, { isAway }) {
    const isGone = Boolean(cellEl.dataset.isOriginalGone)

    cellEl
        .querySelector(".external-badge")
        .classList.toggle("unavailable", isAway || isGone)
    cellEl
        .querySelector(".folderPath > .external-icon")
        .classList.toggle("unavailable", isAway)
}

function writeScopeEyes(folders) {
    for (const iconEl of document.querySelectorAll(
        ":is(.results-title, #emptyResults) .external-icon",
    )) {
        const { resultsFolderId } = iconEl.closest(
            '[data-app-fragment="search-results"]',
        ).dataset
        const folder = folders.get(resultsFolderId)
        if (folder) {
            iconEl.classList.toggle("unavailable", folder.isAway)
        }
    }
}
