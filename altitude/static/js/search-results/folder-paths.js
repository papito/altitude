import { Const } from "../constants.js"
import { isUnavailable } from "../common/external-row.js"
import { cellsOf, loadedThumbnails } from "./cells.js"
import { keepingGridViewport } from "./page-window.js"

/**
 * FOLDER PATHS
 *
 * The folder path rows of the loaded cells (`includes/folder_path_row`) after a change of their paths: a move of the asset, or a
 * rename or a move of any folder on the path. The page reads the whole folder tree again after each, for the explorer's rows or
 * their counts (`common/folder-tree.js`), and hands every tree it reads to this module, which sends no request of its own. The
 * rows are written with the field off too, so turning it on reads nothing.
 *
 * The tree also says which External folders are unavailable, so the eyes of the External assets' cells follow it too: that of the
 * row's icon, and that of the thumbnail's badge (`includes/external_badge`). So does the eye of the icon that says which folder
 * the results are of, in their title, on its filter chip or over no results (`includes/scope_icon`).
 */

/** Puts the folder their assets were moved to on every cell they have: the next tree read gives those cells its path */
export function setFolderOf(assetIds, folderId) {
    for (const assetId of assetIds) {
        for (const cellEl of cellsOf(assetId)) {
            cellEl.dataset.folderId = folderId
        }
    }
}

/**
 * Writes the path of every loaded cell whose folder `tree` lists, which must be the latest read, and whether the directory of an
 * External one can be read. A folder the tree leaves out, as one just deleted, and no folder at all leave their cells as they are.
 */
export function showFolderPaths(tree) {
    const folders = foldersOf(tree)
    writeScopeEyes(folders)

    // A row that comes or goes changes its cell's height, anywhere above the screen too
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

/**
 * What a cell shows of each folder `tree` lists, by the folder's ID: its `path`, the names from the top level down to its own,
 * as the server's `NamedPath` has them, and none for the root; and whether it is of an External folder that is unavailable
 * (`isAway`), which the tree says of the top one alone. It reads no DOM.
 */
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

/**
 * The row as the server renders it: the separator is the own name's, so it shows when the names above are cut. A row that has the
 * path already is left alone, as nearly all are when a tree is read for its counts: the `hidden` one of an asset at the top level
 * too, whose title is empty as the root's path is.
 */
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

/**
 * The eyes of an External asset's cell, each slashed by one class, as the server renders them. The tree knows nothing of single
 * files: the badge of one that was gone as its cell was rendered stays slashed.
 */
function writeEyes(cellEl, { isAway }) {
    const isGone = Boolean(cellEl.dataset.isOriginalGone)

    cellEl
        .querySelector(".external-badge")
        .classList.toggle("unavailable", isAway || isGone)
    cellEl
        .querySelector(".folderPath > .external-icon")
        .classList.toggle("unavailable", isAway)
}

/** The folder is the one that the results fragment says they are of. One that the tree leaves out keeps its eye as it is */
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
