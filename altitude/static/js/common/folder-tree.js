import { Const } from "../constants.js"
import { context } from "../context.js"
import { Folder } from "../models/folder.js"
import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
import { allowHttpStatuses, http } from "../http/client.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import {
    buildContextMenuCtrl,
    buildModalTriggerCtrl,
} from "./context-menu-markup.js"
import { createExternalFollower } from "./external-follower.js"
import { isPaused, isScanning, markExternalRow } from "./external-row.js"
import { focusBack, isLastPressByPointer, keepFocusWithin } from "./focus.js"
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

let _reloadSeq = 0
let _latestReload = null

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
let _countsOnShow = 0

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

function _keepingScroll(render) {
    const scrollerEl = document.getElementById("explorerPanelContent")
    const top = scrollerEl?.scrollTop

    render()

    if (scrollerEl) {
        scrollerEl.scrollTop = top
    }
}

export async function recountIfEmpty(repoId, folderId) {
    await _latestReload
    if (_isEmpty(folderId)) await refreshFolderCounts(repoId)
}

let _askedReads = 0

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

    const expandedIds = _getExpandedFolderIds()
    const refocus = keepFocusWithin(container)

    container.innerHTML = ""
    container.appendChild(_renderRootNode(treeData, repoId))
    _ensureAddControl(treeData, repoId)

    if (window.htmx) {
        htmx.process(container)
    }

    bindSearchTriggers(container)

    _restoreExpandedState(expandedIds)

    applyViewedFolderScope()

    refocus()
}

function _patchAssetCounts(folder) {
    const folderEl = document.getElementById(`folder-${folder.id}`)
    if (!folderEl) return false

    folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
    if (!folder.isRoot) {
        setAssetCount(
            document.getElementById(`folder-count-${folder.id}`),
            folder.numOfAssets,
        )
    }

    return folder.children.every(_patchAssetCounts)
}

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

let _heldExpandedIds = new Set()

function _getExpandedFolderIds() {
    const ids = new Set(_heldExpandedIds)
    _heldExpandedIds.forEach((id) => {
        const folder = Folder.find(id)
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

function _getFolderNodes() {
    return document.querySelectorAll(
        `#rootFolderList .folder[${Const.attributes.folderId}]`,
    )
}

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

function _renderRootNode(folder, repoId) {
    const folderEl = document.createElement("div")
    folderEl.classList.add("folder", "root")
    folderEl.id = `folder-${folder.id}`
    folderEl.setAttribute(Const.attributes.numOfChildren, folder.numOfChildren)
    folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
    folderEl.setAttribute(Const.attributes.folderId, folder.id)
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

function _bindBranchGestures(ctrlEl, folderId) {
    // Browsers send both clicks before `dblclick`, and the first has already
    // toggled the folder by then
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

function _buildMenuCtrl(folder, repoId, folderName) {
    const searchHere = {
        label: "Search here",
        run: () => openSearchPanel({ folderId: folder.id }),
        isDisabled: () => _isEmpty(folder.id),
    }
    const exportAll = {
        label: "Export",
        run: () => _requestExport(folder.id),
        isDisabled: () =>
            _isEmpty(folder.id) &&
            !(folder.isRoot && context.triagedVals().triaged),
    }
    const viewerActions = folder.isRoot ? [exportAll] : [searchHere, exportAll]
    const folderActions = folder.externalFolderId
        ? _externalFolderActions(folder, repoId)
        : [
              ..._folderActions(folder, repoId),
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

function _isEmpty(folderId) {
    return Folder.find(folderId)?.isEmpty() ?? false
}

function _requestExport(folderId) {
    closeOpenContextMenu({ reason: "option picked", returnFocus: true })
    postForBatchOpDialog(Const.batchOps.export, {
        folderId,
        fromFolder: "true",
        ...context.viewVals(),
        ...context.triagedVals(),
    })
}

const _dialogUrl = (repoId, dialog) =>
    `/htmx/folder/r/${repoId}/dialogs/${dialog}`

function _folderActions(folder, repoId) {
    if (!context.holds(Const.permission.organize)) {
        return []
    }

    const actions = [
        {
            label: "Add folder",
            url: _dialogUrl(repoId, "add-folder"),
            vals: { parentId: folder.id, ...context.viewVals() },
        },
    ]

    if (!folder.isRoot) {
        actions.push({
            label: "Rename",
            url: _dialogUrl(repoId, "rename-folder"),
            vals: { id: folder.id },
        })
        actions.push({
            label: "Delete",
            run: ({ currentTarget }) =>
                _deleteFolder(folder, repoId, currentTarget),
            isDisabled: () =>
                !context.holds(Const.permission.recycle) &&
                !_isEmpty(folder.id),
        })
    }

    return actions
}

async function _deleteFolder(folder, repoId, actionEl) {
    if (_isEmpty(folder.id) && (await _deleteIfEmpty(folder, repoId))) return

    actionEl.dataset.appDialogAnchor = `folderMenuCtrl-${folder.id}`
    htmx.ajax("GET", _dialogUrl(repoId, "delete-folder"), {
        source: actionEl,
        target: "#popoverContent",
        swap: "innerHTML",
        values: { id: folder.id },
    })
}

async function _deleteIfEmpty({ id, parentId }, repoId) {
    closeOpenContextMenu({ reason: "option picked", returnFocus: true })
    try {
        const { status, headers } = await http.delete(
            `/htmx/folder/r/${repoId}`,
            {
                params: { id, onlyEmpty: true },
                validateStatus: allowHttpStatuses(409),
            },
        )
        if (status === 409) return false

        if (document.activeElement?.id === `folderMenuCtrl-${id}`) {
            focusBack(
                document.getElementById(`folderMenuCtrl-${parentId}`),
                isLastPressByPointer(),
            )
        }
        const detail = headers[Const.http.successDetailHeader.toLowerCase()]
        document.body.dispatchEvent(
            new CustomEvent(Const.events.folderDeleted, {
                detail: { id, ...JSON.parse(detail) },
            }),
        )
    } catch (error) {
        reportHttpFailure(error)
    }
    return true
}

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
