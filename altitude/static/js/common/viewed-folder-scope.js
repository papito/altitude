import { Const } from "../constants.js"

const SCOPE_MARKER = Const.attributes.viewedScope

let scope = { repoId: null, folderId: null }

export function setViewedFolderScope({ repoId, folderId }) {
    scope = { repoId, folderId: folderId || null }
    console.debug(`Viewed folder scope: ${scope.folderId ?? "none"}`)
    applyViewedFolderScope()
}

export function applyViewedFolderScope() {
    const container = document.getElementById("rootFolderList")

    if (!container) {
        return
    }

    container
        .querySelectorAll(`[${SCOPE_MARKER}]`)
        .forEach((el) => el.removeAttribute(SCOPE_MARKER))

    if (!scope.folderId || scope.repoId !== window.ctx.getRepoId()) {
        return
    }

    const nodeEl = document.getElementById(`folder-${scope.folderId}`)

    if (!nodeEl || nodeEl.dataset.isRoot === "true") {
        return
    }

    nodeEl.setAttribute(SCOPE_MARKER, "true")
}
