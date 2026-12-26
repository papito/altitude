import { Const } from "../constants.js"
import { context } from "../context.js"
import { Folder } from "../models/folder.js"
import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
import { http } from "../http/client.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import {
    buildContextMenuCtrl,
    buildModalTriggerCtrl,
} from "./context-menu-markup.js"
import { createExternalFollower } from "./external-follower.js"
import { isPaused, isScanning, markExternalRow } from "./external-row.js"
import { keepFocusWithin } from "./focus.js"
import { ModalHost } from "./modal.js"
import { reportHttpFailure } from "./request-failure.js"
import { isUnauthorized } from "./session.js"
import { showErrorSnackBar } from "./snackbar.js"
import { markTriagedRow } from "./triaged-row.js"
import { applyViewedFolderScope } from "./viewed-folder-scope.js"
import { postForBatchOpDialog } from "../assets/batch-op-dialog.js"
import { searchOnceFilled } from "../search-results/empty-results.js"
import { showFolderPaths } from "../search-results/folder-paths.js"
import { openSearchPanel } from "../search-results/search-panel.js"
import { bindSearchTriggers } from "../search-results/search-triggers.js"

// ─── public ─────────────────────────────────────────────────────────────────

let _reloadSeq = 0
let _latestReload = null

/** A superseded reload settles with its replacement so callers can act on the current rows. */
export async function reloadFolderTree(repoId) {
    if (!document.getElementById("rootFolderList")) return

    _latestReload = _reload(repoId, ++_reloadSeq)
    await _latestReload
}

async function _reload(repoId, seq) {
    const countsSeqAtStart = _countsSeq

    try {
        const response = await _fetchTree(repoId)
        if (seq !== _reloadSeq) return _latestReload
        // A later count refresh already displayed a newer tree.
        if (_countsOnShow > countsSeqAtStart) return

        _noteTree(response.data)
        _renderTree(response.data, repoId)
        _follow(repoId, response.data)
    } catch (error) {
        if (seq !== _reloadSeq) return _latestReload
        if (_countsOnShow > countsSeqAtStart) return

        console.error("Failed to load folder tree", error)
        _followAfterFailure(error)
        showErrorSnackBar("Failed to load folder tree")
    }
}

let _countsSeq = 0
let _latestCounts = null
// Sequence of the displayed count refresh. Older reloads must leave it in place.
let _countsOnShow = 0

/**
 * Rebuild only if the structure changed or the old rows are gone. A superseded refresh settles with
 * its replacement so callers can act on the current tree. Nothing is asked with Folders off.
 */
export async function refreshFolderCounts(repoId, { isUnasked = false } = {}) {
    if (!context.hasFeature(Const.features.folders)) return

    if (isUnasked && _askedReads > 0) {
        _follower.retry()
        return
    }

    _latestCounts = _refreshCounts(repoId, ++_countsSeq, isUnasked)
    await _latestCounts
}

async function _refreshCounts(repoId, seq, isUnasked) {
    const reloadSeqAtStart = _reloadSeq
    const overtakenBy = () => {
        if (seq !== _countsSeq) return _latestCounts
        return reloadSeqAtStart !== _reloadSeq ? _latestReload : null
    }

    try {
        const response = await _fetchTree(repoId, { isUnasked })
        if (overtakenBy()) return overtakenBy()

        _countsOnShow = seq
        _noteTree(response.data)

        // Once the folders tab has opened, keep polling for the grid even while another tab is active.
        if (!document.getElementById("rootFolderList")) {
            if (_followedRepoId) _follow(repoId, response.data)
            return
        }

        const isSameShape = shapeOf(response.data) === _renderedShape
        _follow(repoId, response.data, { hasChanged: !isSameShape })

        if (isSameShape && _patchAssetCounts(response.data)) return
        if (isUnasked && _isInUse()) return

        if (isUnasked) {
            _keepingScroll(() => _renderTree(response.data, repoId))
        } else {
            _renderTree(response.data, repoId)
        }
    } catch (error) {
        if (overtakenBy()) return overtakenBy()

        console.error("Failed to refresh folder counts", error)
        _followAfterFailure(error)
        if (!isUnasked) {
            showErrorSnackBar("Failed to refresh folder counts")
        }
    }
}

// A failed read must reschedule polling because it never reached _follow.
function _followAfterFailure(error) {
    if (isUnauthorized(error.response?.status)) {
        _follower.stop()
    } else {
        _follower.retry()
    }
}

let _externalFolderIds = new Set()

function _noteTree(tree) {
    _externalFolderIds = new Set(_externalIdsIn(tree))
    showFolderPaths(tree)
    searchOnceFilled(tree)
}

/** IDs of folders that belonged to an External folder in the latest tree, including descendants. */
export function externalFolderIds() {
    return _externalFolderIds
}

function _externalIdsIn({ id, externalFolderId, children }) {
    return [
        ...(externalFolderId ? [id] : []),
        ...children.flatMap(_externalIdsIn),
    ]
}

let _followedRepoId = null

const _follower = createExternalFollower({
    read: () => refreshFolderCounts(_followedRepoId, { isUnasked: true }),
})

function _follow(repoId, treeData, { hasChanged = false } = {}) {
    _followedRepoId = repoId
    _follower.follow(treeData, { hasChanged })
}

export function expectExternalChanges() {
    _follower.expectChanges()
}

function _isInUse() {
    return Boolean(
        document.querySelector(
            "#rootFolderList :is(.context-menu:popover-open, .drop-active, .dragging)",
        ),
    )
}

// Restoring focus and replacing the rows can both move the scroll position.
function _keepingScroll(render) {
    const scrollerEl = document.getElementById("explorerPanelContent")
    const top = scrollerEl?.scrollTop

    render()

    if (scrollerEl) {
        scrollerEl.scrollTop = top
    }
}

// Refresh a stale empty count so Search here and Export become available when the results contain assets.
export async function recountIfEmpty(repoId, folderId) {
    // An in-flight reload may already update the count.
    await _latestReload
    if (_isEmpty(folderId)) await refreshFolderCounts(repoId)
}

// Background polling waits for reads requested by a user action.
let _askedReads = 0

// Reloads and count refreshes must use the same triage scope.
async function _fetchTree(repoId, { isUnasked = false } = {}) {
    const asked = isUnasked ? 0 : 1
    _askedReads += asked

    try {
        return await http.get(`/api/folder/r/${repoId}/tree`, {
            params: context.triagedVals(),
            isUnasked,
        })
    } finally {
        _askedReads -= asked
    }
}

let _renderedShape = null

function _renderTree(treeData, repoId) {
    const container = document.getElementById("rootFolderList")
    if (!container) return

    _renderedShape = shapeOf(treeData)

    // Focus and expansion can change during the fetch, including when a dialog closes.
    const expandedIds = _getExpandedFolderIds()
    const refocus = keepFocusWithin(container)

    container.innerHTML = ""
    container.appendChild(_renderRootNode(treeData, repoId))
    _ensureAddControl(treeData, repoId)

    // Alpine initializes these nodes itself. An explicit initTree would bind its listeners twice.
    if (window.htmx) {
        htmx.process(container)
    }

    // The fragment hydrator ran before these triggers existed.
    bindSearchTriggers(container)

    _restoreExpandedState(expandedIds)

    applyViewedFolderScope()

    refocus()
}

function _patchAssetCounts(folder) {
    const folderEl = document.getElementById(`folder-${folder.id}`)
    if (!folderEl) return false

    folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
    // The root's row shows no count
    if (!folder.isRoot) {
        setAssetCount(
            document.getElementById(`folder-count-${folder.id}`),
            folder.numOfAssets,
        )
    }

    return folder.children.every(_patchAssetCounts)
}

// The controls live outside the rows and survive rebuilds.
function _ensureAddControl(rootFolder, repoId) {
    const hostEl = document.getElementById("folderActions")
    if (!hostEl || hostEl.childElementCount > 0) return
    if (!context.holds(Const.permission.organize)) return

    hostEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addFolderBtn",
            label: "Add folder",
            iconClass: "fas fa-plus",
            url: `/htmx/folder/r/${repoId}/dialogs/add-folder`,
            vals: { parentId: rootFolder.id, ...context.viewVals() },
            buttonClass: "action-button small",
        }),
    )
    if (context.isAdmin()) {
        hostEl.appendChild(
            buildModalTriggerCtrl({
                triggerId: "addExternalFolderBtn",
                label: "Add External folder",
                iconClass: "fas fa-plus",
                url: `/htmx/external-folders/r/${repoId}/dialogs/add`,
                buttonClass: "action-button small",
                host: ModalHost.general,
            }),
        )
    }
    hostEl.hidden = false

    if (window.htmx) {
        htmx.process(hostEl)
    }
}

// ─── snapshot helpers ────────────────────────────────────────────────────────

// Folders that were open when a change left them no subfolders, took them away or put them under a closed one. An Undo can
// bring them back
let _heldExpandedIds = new Set()

function _getExpandedFolderIds() {
    const ids = new Set(_heldExpandedIds)
    _heldExpandedIds.forEach((id) => {
        const folder = Folder.find(id)
        // The user has seen it since, and left it as it is
        if (folder?.isBranch() && folder.parent().isExpanded()) {
            ids.delete(id)
        }
    })
    document
        .querySelectorAll(
            `#rootFolderList .folder[${Const.attributes.expanded}]`,
        )
        .forEach((el) => ids.add(el.dataset.folderId))
    return ids
}

// The controls and child containers also carry the folder ID.
function _getFolderNodes() {
    return document.querySelectorAll(
        `#rootFolderList .folder[${Const.attributes.folderId}]`,
    )
}

// Visit parents first so a moved branch cannot reopen below a closed parent.
function _restoreExpandedState(expandedIds) {
    _getFolderNodes().forEach((el) => {
        if (!expandedIds.has(el.dataset.folderId)) return

        const folder = new Folder(el)
        if (folder.parent()?.isExpanded()) {
            folder.expand()
        }
        if (folder.isExpanded()) {
            expandedIds.delete(folder.id)
        }
    })
    _heldExpandedIds = expandedIds
}

// ─── DOM builders ────────────────────────────────────────────────────────────

function _renderRootNode(folder, repoId) {
    const folderEl = document.createElement("div")
    folderEl.classList.add("folder", "root")
    folderEl.id = `folder-${folder.id}`
    folderEl.setAttribute(Const.attributes.numOfChildren, folder.numOfChildren)
    folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
    folderEl.setAttribute(Const.attributes.folderId, folder.id)
    // No parent attribute: the model walks parents until there is none
    folderEl.setAttribute(Const.attributes.isRoot, "true")
    folderEl.setAttribute(Const.attributes.expanded, "true")

    folderEl.appendChild(_buildRootControls(folder, repoId))
    folderEl.appendChild(_buildChildrenDiv(folder, repoId, true, 0))

    return folderEl
}

function _buildRootControls(folder, repoId) {
    const controlsEl = document.createElement("div")
    controlsEl.classList.add("controls", "dropzone")
    controlsEl.setAttribute(Const.attributes.folderId, folder.id)

    const iconEl = document.createElement("i")
    iconEl.id = `folder-icon-${folder.id}`
    iconEl.className = "fas fa-folder folder-icon"
    _makeSearchTrigger(iconEl, folder.id)

    const nameEl = _buildFolderNameEl(folder, "/")

    const menuCtrlEl = _buildMenuCtrl(folder, repoId, "Root")

    controlsEl.appendChild(menuCtrlEl)
    controlsEl.appendChild(iconEl)
    controlsEl.appendChild(nameEl)

    return controlsEl
}

/** Root children start at depth 1. Descendants inherit the External folder status of the top row. */
function _renderFolderNode(folder, repoId, depth, externalStatus) {
    const folderEl = document.createElement("div")
    folderEl.classList.add("folder")
    folderEl.id = `folder-${folder.id}`
    folderEl.setAttribute(Const.attributes.numOfChildren, folder.numOfChildren)
    folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
    folderEl.setAttribute(Const.attributes.folderId, folder.id)
    folderEl.setAttribute(Const.attributes.parentFolderId, folder.parentId)
    folderEl.style.setProperty("--depth", depth)

    const controlsEl = _buildFolderControls(folder, repoId)
    folderEl.appendChild(controlsEl)
    if (folder.isTriaged) {
        markTriagedRow(folderEl, controlsEl, "Triaged folder")
    }
    const statusHere = folder.externalFolderStatus ?? externalStatus
    if (folder.externalFolderId) {
        markExternalRow({ folder, nodeEl: folderEl, status: statusHere })
    }
    folderEl.appendChild(
        _buildChildrenDiv(folder, repoId, false, depth, statusHere),
    )

    return folderEl
}

function _buildFolderControls(folder, repoId) {
    const controlsEl = document.createElement("div")
    controlsEl.classList.add("controls")
    if (!folder.externalFolderId) {
        controlsEl.classList.add("drag-drop", "dropzone")
    }
    controlsEl.setAttribute(Const.attributes.folderId, folder.id)

    const nameEl = _buildFolderNameEl(folder, folder.name)
    const iconCtrlEl = _buildFolderIconCtrl(folder)

    const menuCtrlEl = _buildMenuCtrl(folder, repoId, folder.name)

    // Dotted guide from the ⋯ button to the icon; its width is the row's indent
    const traceEl = document.createElement("span")
    traceEl.className = "trace"

    controlsEl.appendChild(menuCtrlEl)
    controlsEl.appendChild(traceEl)
    controlsEl.appendChild(iconCtrlEl)
    controlsEl.appendChild(nameEl)
    controlsEl.appendChild(
        buildAssetCountEl(`folder-count-${folder.id}`, folder.numOfAssets),
    )

    return controlsEl
}

// Preserve these IDs across rebuilds for focus restoration, dialog anchors, and icon updates.
function _buildFolderIconCtrl(folder) {
    const isBranch = folder.numOfChildren > 0

    const ctrlEl = document.createElement("button")
    ctrlEl.type = "button"
    ctrlEl.id = `expand-folder-children-${folder.id}`
    ctrlEl.className = "expand-ctrl"
    ctrlEl.setAttribute(Const.attributes.folderId, folder.id)

    const iconEl = document.createElement("i")
    iconEl.id = `folder-icon-${folder.id}`
    iconEl.className = `fas ${isBranch ? "fa-folder-plus" : "fa-folder"} folder-icon`
    iconEl.setAttribute("aria-hidden", "true")
    ctrlEl.appendChild(iconEl)

    if (isBranch) {
        ctrlEl.setAttribute("aria-label", `Subfolders of ${folder.name}`)
        ctrlEl.setAttribute("aria-controls", `children-${folder.id}`)
        ctrlEl.setAttribute("aria-expanded", "false")
        ctrlEl.title = "Show subfolders. Double-click to show all levels"
        _bindBranchGestures(ctrlEl, folder.id)
    } else {
        ctrlEl.setAttribute("aria-label", `Open folder ${folder.name}`)
        _makeSearchTrigger(ctrlEl, folder.id)
    }

    return ctrlEl
}

/**
 * A double click sends both clicks first. Toggle on the first and ignore the second so the double
 * click can use the initial state. Keyboard clicks have detail 0 and toggle without a double click.
 */
function _bindBranchGestures(ctrlEl, folderId) {
    let startedExpanded = null

    ctrlEl.addEventListener("click", (event) => {
        event.preventDefault()
        event.stopPropagation()

        if (!ctrlEl.isConnected || event.detail > 1) return

        const folder = Folder.find(folderId)
        if (!folder) return

        const expanded = folder.isExpanded()
        startedExpanded = event.detail === 1 ? expanded : null

        if (expanded) {
            folder.collapse()
        } else {
            folder.expand()
        }
    })

    ctrlEl.addEventListener("dblclick", (event) => {
        event.preventDefault()
        event.stopPropagation()

        const wasExpanded = startedExpanded
        startedExpanded = null

        if (!ctrlEl.isConnected || wasExpanded === null) return

        const folder = Folder.find(folderId)
        if (!folder) return

        if (wasExpanded) {
            folder.collapse()
        } else {
            folder.expandAll()
        }
    })
}

function _buildFolderNameEl(folder, label) {
    const el = document.createElement("span")
    el.id = `folderName-${folder.id}`
    el.className = "folder-name"
    _makeSearchTrigger(el, folder.id)
    el.textContent = label
    return el
}

function _makeSearchTrigger(el, folderId) {
    el.setAttribute("data-app-search", "click")
    el.setAttribute("data-app-search-folder-id", folderId)
}

// Keep the trigger ID stable because folder dialogs return focus to it.
function _buildMenuCtrl(folder, repoId, folderName) {
    const searchHere = {
        label: "Search here",
        run: () => openSearchPanel({ folderId: folder.id }),
        isDisabled: () => _isEmpty(folder.id),
    }
    const exportAll = {
        label: "Export",
        run: () => _requestExport(folder.id),
        // The root's count leaves out the triaged assets that are in no folder, which its Export takes
        isDisabled: () =>
            _isEmpty(folder.id) &&
            !(folder.isRoot && context.triagedVals().triaged),
    }
    const viewerActions = folder.isRoot ? [exportAll] : [searchHere, exportAll]
    const folderActions = folder.externalFolderId
        ? _externalFolderActions(folder, repoId)
        : [
              ..._folderActions(folder).map(
                  ({ label, dialog, vals, isDisabled }) => ({
                      label,
                      url: `/htmx/folder/r/${repoId}/dialogs/${dialog}`,
                      vals,
                      isDisabled,
                  }),
              ),
              ..._libraryHistoryAction(folder, repoId),
          ]
    const separator = folderActions.length > 0 ? [{ separator: true }] : []

    return buildContextMenuCtrl({
        triggerId: `folderMenuCtrl-${folder.id}`,
        panelId: `menu-${folder.id}`,
        ariaLabel: `Actions for folder ${folderName}`,
        entityAttr: Const.attributes.folderId,
        entityId: folder.id,
        actions: [...viewerActions, ...separator, ...folderActions],
    })
}

// An open menu can outlive the tree that supplied its count.
function _isEmpty(folderId) {
    return Folder.find(folderId)?.isEmpty() ?? false
}

/** Unlike the Selection's Export dialog, this one stays open when the results change: it does not depend on them. */
function _requestExport(folderId) {
    closeOpenContextMenu({ reason: "option picked", returnFocus: true })
    postForBatchOpDialog(Const.batchOps.export, {
        folderId,
        fromFolder: "true",
        ...context.viewVals(),
        ...context.triagedVals(),
    })
}

function _folderActions(folder) {
    if (!context.holds(Const.permission.organize)) {
        return []
    }

    const actions = [
        {
            label: "Add folder",
            dialog: "add-folder",
            // The dialog carries the view to its add: a folder added in Triage is a Triaged folder
            vals: { parentId: folder.id, ...context.viewVals() },
        },
    ]

    if (!folder.isRoot) {
        actions.push({
            label: "Rename",
            dialog: "rename-folder",
            vals: { id: folder.id },
        })
        // Deleting a nonempty folder also recycles its assets, including those in descendants.
        actions.push({
            label: "Delete",
            dialog: "delete-folder",
            vals: { id: folder.id },
            isDisabled: () =>
                !context.holds(Const.permission.recycle) &&
                !_isEmpty(folder.id),
        })
    }

    return actions
}

// The root can open history for deleted External folders even when no External folder rows remain.
function _libraryHistoryAction(folder, repoId) {
    if (!folder.isRoot || !context.isAdmin()) {
        return []
    }
    return [
        {
            label: "External folder history",
            url: `/htmx/external-folders/r/${repoId}/dialogs/history`,
            host: ModalHost.general,
        },
    ]
}

function _externalFolderActions(folder, repoId) {
    const status = folder.externalFolderStatus
    if (!status || !context.isAdmin()) {
        return []
    }

    const vals = { externalFolderId: folder.externalFolderId }
    const dialogs = `/htmx/external-folders/r/${repoId}/dialogs`

    return [
        {
            label: "Scan now",
            run: () => _scanNow(repoId, vals),
            isDisabled: () => isPaused(status) || isScanning(status),
        },
        {
            label: "External folder…",
            url: `${dialogs}/external-folder`,
            vals,
            host: ModalHost.general,
        },
        {
            label: "History",
            url: `${dialogs}/history`,
            vals,
            host: ModalHost.general,
        },
        { label: "Delete…", url: `${dialogs}/delete`, vals },
    ]
}

/** Answered as the scan starts; the rows follow it */
async function _scanNow(repoId, vals) {
    closeOpenContextMenu({ reason: "option picked", returnFocus: true })
    try {
        const { headers } = await http.put(
            `/htmx/external-folders/r/${repoId}/scan`,
            vals,
        )
        const detail = headers[Const.http.successDetailHeader.toLowerCase()]
        document.body.dispatchEvent(
            new CustomEvent(Const.events.externalFoldersChanged, {
                detail: JSON.parse(detail),
            }),
        )
    } catch (error) {
        reportHttpFailure(error)
    }
}

function _buildChildrenDiv(folder, repoId, isRoot, depth, externalStatus) {
    const childrenEl = document.createElement("div")
    childrenEl.className = "children"
    childrenEl.id = `children-${folder.id}`
    childrenEl.setAttribute(Const.attributes.folderId, folder.id)

    if (!isRoot) {
        childrenEl.style.display = "none"
    }

    folder.children.forEach((child) => {
        childrenEl.appendChild(
            _renderFolderNode(child, repoId, depth + 1, externalStatus),
        )
    })

    return childrenEl
}
