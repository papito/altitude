import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { isSearchOut, searchAgain } from "./search.js"

/**
 * THE EMPTY STATE
 *
 * Results that found nothing (`#emptyResults`, `includes/search_results`) are searched again once assets have come meanwhile, as
 * after an External folder was added to an empty Library, whose scans the explorer's tree follows. The tree read for its rows says
 * so (`common/folder-tree.js`), and nothing is asked for this. Only then: with anything on show, a search would take the place, the
 * Selection and the scroll of whoever looks at it. Nor while it would take the focus from what it replaces: it waits for the next
 * tree then.
 */

// The search that was run again and what the tree counted then. Where it found nothing all the same, it runs no more for that count
let tried = null

/** `tree` is the folder tree as it was just read */
export function searchOnceFilled(tree) {
    const searchParams = Alpine.store(Const.state.searchParams)

    if (
        !document.getElementById("emptyResults") ||
        !searchParams.showsWholeFolder()
    ) {
        tried = null
        return
    }

    const { folderId } = searchParams.shownParams()
    const count = countIn(tree, folderId ?? tree.id)
    const attempt = `${folderId} ${count}`

    if (count > 0 && attempt !== tried && !isSearchOut() && !isInUse()) {
        tried = attempt
        searchAgain()
    }
}

/** Whether the focus is on something that a search would take away, such as a link of the results title */
function isInUse() {
    return document.getElementById("content")?.contains(document.activeElement)
}

/** How many assets the tree counts in the folder and below it: none for one it does not list */
function countIn(folder, folderId) {
    if (folder.id === folderId) {
        return folder.numOfAssets
    }
    return folder.children.reduce(
        (found, child) => found || countIn(child, folderId),
        0,
    )
}
