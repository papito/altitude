/**
 * JSON-driven folder tree. The tree endpoint returns every folder listed, so expansion and context
 * menus need no request; a rebuild restores expansion, the viewed folder scope and focus.
 *
 * The tree lists the Triaged folders, and its counts take in the triaged assets, only where
 * triaged assets are in scope: in Triage, and in Browse with "Show triaged items" on. It is
 * rendered again when that changes (`fragments/explorer.js`). A Triaged folder's row is marked
 * (`triaged-row.js`): its icon takes Triage's accent, unless the viewed scope's green covers it, and
 * in Browse its name is followed by "(triage)".
 *
 * The row of a folder of an External folder is marked (`external-row.js`) and mirrors a directory on the
 * server, so it is neither dragged nor dropped on, and its menu offers nothing that would change it. What the
 * External folder is doing follows the name of its top folder. A scan changes the rows with nobody's doing, so
 * while the tree has an External folder it is read again now and then (`external-follower.js`).
 *
 * A non-root row shows its folder's recursive asset count, never of recycled assets; the root shows
 * none, since the nav carries the repository total. A branch's icon button expands and collapses
 * it; a leaf's is a search trigger, as the name is. Indentation is the `--depth` custom property,
 * from which the CSS sizes the `.trace` cell between the ⋯ button and the icon.
 *
 * Every tree read, unless a later read has taken its place, also tells the results, whichever explorer tab is on show: the grid's
 * cells take their folder paths and their eyes from it (`search-results/folder-paths.js`), and results that found nothing are
 * searched again once there is something (`search-results/empty-results.js`).
 */
import { Const } from "../constants.js"
import { context } from "../context.js"
import { Folder } from "../models/folder.js"
import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
import { http } from "../http/client.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import {
    buildContextMenuCtrl,
    buildModalTriggerCtrl,
    buildNoMenuCell,
} from "./context-menu-markup.js"
import { createExternalFollower } from "./external-follower.js"
import { isPaused, isScanning, markExternalRow } from "./external-row.js"
import { ModalHost } from "./modal.js"
import { reportFailure } from "./request-failure.js"
import { isUnauthorized } from "./session.js"
import { showErrorSnackBar } from "./snackbar.js"
import { markTriagedRow } from "./triaged-row.js"
import { applyViewedFolderScope } from "./viewed-folder-scope.js"
import { searchOnceFilled } from "../search-results/empty-results.js"
import { showFolderPaths } from "../search-results/folder-paths.js"
import { openSearchPanel } from "../search-results/search-panel.js"
import { bindSearchTriggers } from "../search-results/search-triggers.js"

// ─── public ─────────────────────────────────────────────────────────────────

// A reload started while a fetch is in flight discards the older response, so a stale tree is never
// rendered
let _reloadSeq = 0
let _latestReload = null

/**
 * Fetches nothing while another explorer tab is active: the folders tab fetches its tree when shown.
 * A reload superseded by a newer one settles with it, so what its caller does next to a row it does
 * to the tree on show.
 */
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
        // A count refresh asked for after it has answered before it, with a tree as new or newer
        if (_countsOnShow > countsSeqAtStart) return

        _noteTree(response.data)
        _renderTree(response.data, repoId)
        _follow(repoId, response.data)
    } catch (error) {
        // A newer reload superseded this one - let it report its own outcome
        if (seq !== _reloadSeq) return _latestReload
        if (_countsOnShow > countsSeqAtStart) return

        console.error("Failed to load folder tree", error)
        _followAfterFailure(error)
        showErrorSnackBar("Failed to load folder tree")
    }
}

// Same guard for count refreshes, which never replace the DOM unless they have to
let _countsSeq = 0
let _latestCounts = null
// The latest of them whose answer is on show, which an older reload still out must not write over
let _countsOnShow = 0

/**
 * Patches each row's asset count in place, leaving expansion, focus and open menus alone, and
 * stands down if a full reload started meanwhile. One that a newer read has overtaken settles with that, as a
 * reload does, so what its caller does next goes by the latest tree. A tree that differs in more than its counts is
 * rendered in full: restoring assets can un-recycle their folders, a Triaged folder that comes to
 * hold a sorted asset (a sort, a move) enters Browse with the folders above it, and an External
 * folder can have been paused, or found unavailable, since.
 *
 * With `isUnasked` nobody did anything that it follows, so it disturbs nobody: it is put off while a read is out that
 * somebody's doing asked for, rows that a menu is open in or something is dragged over are not built again under the
 * user's hand but by a later read, the explorer does not scroll, and a failure is logged alone. One for want of a
 * session is the last such read: the page stays as it is, and what somebody does next leads to the login.
 */
export async function refreshFolderCounts(repoId, { isUnasked = false } = {}) {
    if (isUnasked && _askedReads > 0) {
        // The answer of that one says when the next is due, unless it fails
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

        // Another explorer tab is active: the next render of the folders tab fetches fresh counts. What was followed on that tab
        // still is, for the results. The Trash's page has no explorer, and follows nothing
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

/**
 * A read failed, and the follower's next read waits for the answer of one: of a read that nobody asked for, and of one that
 * overtook it, which drops its answer. So it reads again later, unless the session has ended
 */
function _followAfterFailure(error) {
    if (isUnauthorized(error.response?.status)) {
        _follower.stop()
    } else {
        _follower.retry()
    }
}

// The folders of External folders that the tree listed as it was last read
let _externalFolderIds = new Set()

/** The tree as it was just read, for what is beside its rows */
function _noteTree(tree) {
    _externalFolderIds = new Set(_externalIdsIn(tree))
    showFolderPaths(tree)
    searchOnceFilled(tree)
}

/**
 * What tells which of them are gone after a change: a deleted External folder takes its folders along, and a removal of assets
 * those it leaves empty
 */
export function externalFolderIds() {
    return _externalFolderIds
}

function _externalIdsIn({ id, externalFolderId, children }) {
    return [
        ...(externalFolderId ? [id] : []),
        ...children.flatMap(_externalIdsIn),
    ]
}

// The Library whose tree was read last, a page's one
let _followedRepoId = null

const _follower = createExternalFollower({
    read: () => refreshFolderCounts(_followedRepoId, { isUnasked: true }),
})

function _follow(repoId, treeData, { hasChanged = false } = {}) {
    _followedRepoId = repoId
    _follower.follow(treeData, { hasChanged })
}

/** An External folder was just added, changed or scanned, so its rows are about to change: they are read often for a while */
export function expectExternalChanges() {
    _follower.expectChanges()
}

/** Whether a menu of the rows is open, or something is dragged that could be dropped on one */
function _isInUse() {
    return Boolean(
        document.querySelector(
            "#rootFolderList :is(.context-menu:popover-open, .drop-active, .dragging)",
        ),
    )
}

/** Rows built again would scroll the explorer, as the focus is put back and as the list is empty in between */
function _keepingScroll(render) {
    const scrollerEl = document.getElementById("explorerPanelContent")
    const top = scrollerEl?.scrollTop

    render()

    if (scrollerEl) {
        scrollerEl.scrollTop = top
    }
}

/**
 * For results that found something in the folder: refreshes the counts while its row counts nothing. The
 * page refreshes them after its own changes alone, so assets that came by a Watch folder, or from another
 * tab or account, would be on screen with the folder's Search here still disabled. It asks once per
 * results, so a folder still counted empty after it sends nothing more.
 */
export async function recountIfEmpty(repoId, folderId) {
    // A reload under way brings the counts
    await _latestReload
    if (_isEmpty(folderId)) await refreshFolderCounts(repoId)
}

// How many reads are out that somebody's doing asked for
let _askedReads = 0

/**
 * The reloads and the count refreshes ask alike, so a refresh never patches counts of another
 * scope into the rows. `triaged=true` only where triaged assets are in scope, never a null.
 */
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

// What the rendered tree was rendered from, counts aside (`shapeOf`)
let _renderedShape = null

function _renderTree(treeData, repoId) {
    const container = document.getElementById("rootFolderList")
    if (!container) return

    _renderedShape = shapeOf(treeData)

    // Snapshot only now: expansion or focus may have changed while the fetch was in flight (a
    // dialog returns focus to a menu control as its operation completes)
    const expandedIds = _getExpandedFolderIds()
    const focusedId = _getFocusedTreeControlId()

    container.innerHTML = ""
    container.appendChild(_renderRootNode(treeData, repoId))
    _ensureAddControl(treeData, repoId)

    // Alpine's mutation observer initializes the new subtree; an explicit `initTree` would
    // initialize every component twice, duplicating listeners
    if (window.htmx) {
        htmx.process(container)
    }

    // Built after the tab settled, so the fragment hydration of search triggers missed it
    bindSearchTriggers(container)

    _restoreExpandedState(expandedIds)

    // The highlight follows the displayed results, so the latest scope applies even if a
    // navigation changed it during the fetch
    applyViewedFolderScope()

    if (focusedId) {
        document.getElementById(focusedId)?.focus()
    }
}

/**
 * Returns false as soon as a folder has no row, as when the tab was opened again and its first
 * render is still to come
 */
function _patchAssetCounts(folder) {
    const folderEl = document.getElementById(`folder-${folder.id}`)
    if (!folderEl) return false

    if (!folder.isRoot) {
        folderEl.setAttribute(Const.attributes.numOfAssets, folder.numOfAssets)
        setAssetCount(
            document.getElementById(`folder-count-${folder.id}`),
            folder.numOfAssets,
        )
    }

    return folder.children.every(_patchAssetCounts)
}

/**
 * Builds the "Add folder" control on the first render, and beside it, for an Admin, "Add External folder"; their host
 * lives outside the tree, so rebuilds leave it alone.
 */
function _ensureAddControl(rootFolder, repoId) {
    const hostEl = document.getElementById("folderActions")
    if (!hostEl || hostEl.childElementCount > 0) return
    // Without Organize the host stays hidden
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

function _getExpandedFolderIds() {
    const ids = new Set()
    document
        .querySelectorAll(
            `#rootFolderList .folder[${Const.attributes.expanded}]`,
        )
        .forEach((el) => ids.add(el.dataset.folderId))
    return ids
}

/** The `.folder` nodes in document order (controls and children containers carry the ID too) */
function _getFolderNodes() {
    return document.querySelectorAll(
        `#rootFolderList .folder[${Const.attributes.folderId}]`,
    )
}

function _getFocusedTreeControlId() {
    const activeEl = document.activeElement
    const container = document.getElementById("rootFolderList")

    return container?.contains(activeEl) && activeEl.id ? activeEl.id : null
}

/**
 * Re-expands surviving branches. Document order decides a parent before its children, and a branch
 * is restored only under an expanded parent, so whatever moved beneath a collapsed parent comes
 * back collapsed and that parent's next click reveals one level, as the model's reset invariant
 * requires.
 */
function _restoreExpandedState(expandedIds) {
    _getFolderNodes().forEach((el) => {
        if (!expandedIds.has(el.dataset.folderId)) return

        const folder = new Folder(el)
        if (folder.parent()?.isExpanded()) {
            folder.expand()
        }
    })
}

// ─── DOM builders ────────────────────────────────────────────────────────────

/**
 * The root is always expanded; its icon and name search the root. In Triage, where a folder's name
 * searches the triaged assets in it, the root is the whole repository, so both do nothing
 * (`routeOf` in `search-results/search-triggers.js`).
 */
function _renderRootNode(folder, repoId) {
    const folderEl = document.createElement("div")
    folderEl.classList.add("folder", "root")
    folderEl.id = `folder-${folder.id}`
    folderEl.setAttribute(Const.attributes.numOfChildren, folder.numOfChildren)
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

    // ⋯ menu button | icon | folder-name (no asset count on the root row)
    controlsEl.appendChild(menuCtrlEl)
    controlsEl.appendChild(iconEl)
    controlsEl.appendChild(nameEl)

    return controlsEl
}

/**
 * `depth` is 1 for direct children of the root. `externalStatus` is that of the External folder the folder
 * above is in, which the tree gives with its top folder alone
 */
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
    // The root is never triaged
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

    // ⋯ menu button | trace | icon | folder-name | asset count
    controlsEl.appendChild(menuCtrlEl)
    controlsEl.appendChild(traceEl)
    controlsEl.appendChild(iconCtrlEl)
    controlsEl.appendChild(nameEl)
    controlsEl.appendChild(
        buildAssetCountEl(`folder-count-${folder.id}`, folder.numOfAssets),
    )

    return controlsEl
}

/**
 * A non-root folder's icon button. Its IDs are stable across rebuilds, for focus restoration, a
 * leaf's dialog anchor and the model's glyph updates. A branch's toggles expansion and never
 * navigates, with `aria-expanded` kept by the model; a leaf's is a search trigger, as the name is.
 */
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
 * Single- and double-click on a branch control.
 *
 * A pointer double-click arrives as click (`detail` 1), click (`detail` 2), then `dblclick`. The
 * first click toggles at once, with no single-click delay. Every later click of the sequence is
 * ignored, since a second toggle would undo the first. `dblclick` then acts on the state captured
 * before the first click: a branch that started collapsed opens every level, one that started
 * expanded stays closed.
 *
 * Keyboard activation sends a click with `detail` 0 and no `dblclick`, so each is a plain toggle.
 * The captured state belongs to this control and is cleared once used, so a control replaced by a
 * rebuild between the clicks acts on nothing.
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

/**
 * Navigating to a folder is a search: the element declares its one parameter and
 * `search-results/search-triggers.js` combines it with the current search and decides what the
 * click does outside Browse.
 */
function _makeSearchTrigger(el, folderId) {
    el.setAttribute("data-app-search", "click")
    el.setAttribute("data-app-search-folder-id", folderId)
}

/**
 * The folder's ⋯ menu cell. The trigger ID is stable across rebuilds, since folder dialogs return
 * focus to it. Search here is offered to every account but not on the root, which is no filter, and
 * is disabled while the folder is empty, where it could find nothing; the folder's actions follow,
 * then on the root an Admin's "External folder history", and a menu with no action is the empty cell.
 */
function _buildMenuCtrl(folder, repoId, folderName) {
    const searchHere = folder.isRoot
        ? []
        : [
              {
                  label: "Search here",
                  run: () => openSearchPanel({ folderId: folder.id }),
                  isDisabled: () => _isEmpty(folder.id),
              },
          ]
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
    const separator =
        searchHere.length > 0 && folderActions.length > 0
            ? [{ separator: true }]
            : []
    const actions = [...searchHere, ...separator, ...folderActions]

    if (actions.length === 0) {
        return buildNoMenuCell()
    }

    return buildContextMenuCtrl({
        triggerId: `folderMenuCtrl-${folder.id}`,
        panelId: `menu-${folder.id}`,
        ariaLabel: `Actions for folder ${folderName}`,
        entityAttr: Const.attributes.folderId,
        entityId: folder.id,
        actions,
    })
}

/** As the tree last counted it, which can be other than the tree the menu was built from */
function _isEmpty(folderId) {
    return Folder.find(folderId)?.isEmpty() ?? false
}

/**
 * The folder's actions: all of them need Organize. Delete is there without Recycle too, which it takes
 * while the folder is not empty, and is disabled then.
 */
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
        // Deleting recycles the assets in the folder and its subfolders: without Recycle, only an empty
        // folder can be deleted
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

/**
 * The root's "External folder history", an Admin's alone: the History dialog of the whole Library, deleted External
 * folders included, with no External folder of its own, so that one deleted is restored or purged now from there where
 * the Library has no other. It shows whether or not the Library has any history, as the tree does not know.
 */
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

/**
 * The actions of an External folder, on its top folder's row, an Admin's alone. The folders below it mirror the directory and
 * have none. It is changed, paused and decided on in its dialog. History opens the External folder history on its
 * side, where "All" reads the whole Library's, as the root's "External folder history" does.
 */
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
    const path = `/htmx/external-folders/r/${repoId}/scan`

    try {
        const { headers } = await http.put(path, vals)
        const detail = headers[Const.http.successDetailHeader.toLowerCase()]
        document.body.dispatchEvent(
            new CustomEvent(Const.events.externalFoldersChanged, {
                detail: JSON.parse(detail),
            }),
        )
    } catch (error) {
        const { status, headers, data } = error.response ?? {}
        reportFailure({
            status,
            contentType: headers?.["content-type"],
            text: data,
            path,
        })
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
