import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { isSearchOut, searchAgain } from "./search.js"

let tried = null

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

function isInUse() {
    return document.getElementById("content")?.contains(document.activeElement)
}

function countIn(folder, folderId) {
    if (folder.id === folderId) {
        return folder.numOfAssets
    }
    return folder.children.reduce(
        (found, child) => found || countIn(child, folderId),
        0,
    )
}
