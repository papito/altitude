import { Const } from "../constants.js"
import { context } from "../context.js"
import { http } from "../http/client.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import {
    buildContextMenuCtrl,
    buildModalTriggerCtrl,
    buildNoMenuCell,
} from "./context-menu-markup.js"
import { keepFocusWithin } from "./focus.js"
import { showErrorSnackBar } from "./snackbar.js"
import { bindSearchTriggers } from "../search-results/search-triggers.js"

const SCOPE_MARKER = Const.attributes.viewedScope

let _reloadSeq = 0

export async function reloadAlbumList(repoId) {
    const seq = ++_reloadSeq

    try {
        const response = await http.get(`/api/album/r/${repoId}/list`)
        if (seq !== _reloadSeq) return

        _render(response.data, repoId)
    } catch (error) {
        if (seq !== _reloadSeq) return

        console.error("Failed to load albums", error)
        showErrorSnackBar("Failed to load albums")
    }
}

let _countsSeq = 0

export async function refreshAlbumCounts(repoId) {
    if (!document.getElementById("albumList")) return

    const seq = ++_countsSeq
    const reloadSeqAtStart = _reloadSeq

    try {
        const response = await http.get(`/api/album/r/${repoId}/list`)
        if (seq !== _countsSeq || reloadSeqAtStart !== _reloadSeq) return

        const container = document.getElementById("albumList")
        if (!container) return

        if (
            shapeOf(response.data) !== _renderedShape ||
            !_patchAssetCounts(response.data)
        ) {
            _render(response.data, repoId)
        }
    } catch (error) {
        if (seq !== _countsSeq || reloadSeqAtStart !== _reloadSeq) return

        console.error("Failed to refresh album counts", error)
        showErrorSnackBar("Failed to refresh album counts")
    }
}

let _viewedAlbumId = null

export function setViewedAlbum(albumId) {
    _viewedAlbumId = albumId || null
    _applyViewedAlbum()
}

let _renderedShape = null

function _render(albums, repoId) {
    const container = document.getElementById("albumList")
    if (!container) return

    _renderedShape = shapeOf(albums)

    const refocus = keepFocusWithin(container, [
        document.getElementById("albumActions"),
        document.getElementById("noAlbums"),
    ])

    container.replaceChildren(
        ...albums.map((album) => _buildAlbumRow(album, repoId)),
    )
    _ensureAddControls(repoId)
    _showAddControl(albums.length === 0)

    if (window.htmx) {
        htmx.process(container)
    }

    bindSearchTriggers(container)

    _applyViewedAlbum()

    refocus()
}

function _ensureAddControls(repoId) {
    const actionsEl = document.getElementById("albumActions")
    if (actionsEl.childElementCount > 0) return
    if (!context.holds(Const.permission.organize)) return

    const url = `/htmx/album/r/${repoId}/dialogs/add-album`

    actionsEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addAlbumBtn",
            label: "Add album",
            iconClass: "fas fa-plus",
            url,
            buttonClass: "action-button small",
        }),
    )

    const noAlbumsEl = document.getElementById("noAlbums")
    noAlbumsEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addFirstAlbumBtn",
            label: "Add your first album",
            iconClass: "fas fa-plus",
            url,
            buttonClass: "action-button primary",
        }),
    )

    if (window.htmx) {
        htmx.process(actionsEl)
        htmx.process(noAlbumsEl)
    }
}

function _showAddControl(isEmpty) {
    document.getElementById("albumActions").hidden = isEmpty
    document.getElementById("noAlbums").hidden = !isEmpty
}

function _patchAssetCounts(albums) {
    return albums.every((album) => {
        const el = document.getElementById(`album-count-${album.id}`)
        if (!el) return false

        setAssetCount(el, album.numOfAssets)
        return true
    })
}

function _applyViewedAlbum() {
    const container = document.getElementById("albumList")
    if (!container) return

    container
        .querySelectorAll(`[${SCOPE_MARKER}]`)
        .forEach((el) => el.removeAttribute(SCOPE_MARKER))

    if (!_viewedAlbumId) return

    document
        .getElementById(`album-${_viewedAlbumId}`)
        ?.setAttribute(SCOPE_MARKER, "true")
}

function _buildAlbumRow(album, repoId) {
    const albumEl = document.createElement("div")
    albumEl.className = "album"
    albumEl.id = `album-${album.id}`
    albumEl.setAttribute(Const.attributes.albumId, album.id)

    const controlsEl = document.createElement("div")
    controlsEl.classList.add("controls", "dropzone")
    controlsEl.setAttribute(Const.attributes.albumId, album.id)

    const iconEl = document.createElement("i")
    iconEl.id = `album-icon-${album.id}`
    iconEl.className = "fas fa-images album-icon"
    _makeSearchTrigger(iconEl, album.id)

    const nameEl = document.createElement("span")
    nameEl.id = `albumName-${album.id}`
    nameEl.className = "album-name"
    nameEl.textContent = album.name
    _makeSearchTrigger(nameEl, album.id)

    controlsEl.appendChild(_buildMenuCtrl(album, repoId))
    controlsEl.appendChild(iconEl)
    controlsEl.appendChild(nameEl)
    controlsEl.appendChild(
        buildAssetCountEl(`album-count-${album.id}`, album.numOfAssets),
    )

    albumEl.appendChild(controlsEl)
    return albumEl
}

function _makeSearchTrigger(el, albumId) {
    el.setAttribute("data-app-search", "click")
    el.setAttribute("data-app-search-album-id", albumId)
}

function _buildMenuCtrl(album, repoId) {
    if (!context.holds(Const.permission.organize)) {
        return buildNoMenuCell()
    }

    const actions = [
        { label: "Rename", dialog: "rename-album" },
        { label: "Delete", dialog: "delete-album" },
    ]

    return buildContextMenuCtrl({
        triggerId: `albumMenuCtrl-${album.id}`,
        panelId: `albumMenu-${album.id}`,
        ariaLabel: `Actions for album ${album.name}`,
        entityAttr: Const.attributes.albumId,
        entityId: album.id,
        actions: actions.map(({ label, dialog }) => ({
            label,
            url: `/htmx/album/r/${repoId}/dialogs/${dialog}`,
            vals: { id: album.id },
        })),
    })
}
