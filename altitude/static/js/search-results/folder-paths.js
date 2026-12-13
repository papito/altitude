import { Const } from "../constants.js"
import { cellsOf, loadedThumbnails } from "./cells.js"
import { keepingGridViewport } from "./page-window.js"

/**
 * FOLDER PATHS
 *
 * The folder path rows of the loaded cells (`includes/folder_path_row`) after a change of their paths: a move of the asset, or a
 * rename or a move of any folder on the path. The page reads the whole folder tree again after each, for the explorer's rows or
 * their counts (`common/folder-tree.js`), and hands every tree it reads to this module, which sends no request of its own. The
 * rows are written with the field off too, so turning it on reads nothing.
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
 * Writes the path of every loaded cell whose folder `tree` lists, which must be the latest read. A folder the tree leaves out, as
 * one just deleted, and no folder at all leave their cells as they are.
 */
export function showFolderPaths(tree) {
    const folders = foldersOf(tree)

    // A row that comes or goes changes its cell's height, anywhere above the screen too
    keepingGridViewport(document.getElementById("assets"), () => {
        for (const thumbnailEl of loadedThumbnails()) {
            const cellEl = thumbnailEl.closest(".cell")
            const folder = folders.get(cellEl.dataset.folderId)
            if (folder) {
                writeRow(cellEl.querySelector(".folderPath"), folder)
            }
        }
    })
}

/**
 * What a cell shows of each folder `tree` lists, by the folder's ID: its `path`, the names from the top level down to its own,
 * as the server's `NamedPath` has them, and none for the root. It reads no DOM.
 */
export function foldersOf(tree) {
    const folders = new Map()

    const add = (folder, path) => {
        folders.set(folder.id, { path })
        folder.children.forEach((child) => add(child, [...path, child.name]))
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
