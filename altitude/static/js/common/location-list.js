import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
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
import { ModalHost } from "./modal.js"
import { showErrorSnackBar } from "./snackbar.js"
import { markTriagedRow } from "./triaged-row.js"
import { bindSearchTriggers } from "../search-results/search-triggers.js"

const SCOPE_MARKER = Const.attributes.viewedScope
const EXPANDED = Const.attributes.expanded
const CATEGORY_KIND = "category"

let _reloadSeq = 0

export async function reloadLocationList(repoId) {
    if (!document.getElementById("locationList")) return

    const seq = ++_reloadSeq

    try {
        const response = await _fetchList(repoId)
        if (seq !== _reloadSeq) return

        _render(response.data, repoId)
    } catch (error) {
        if (seq !== _reloadSeq) return

        console.error("Failed to load locations", error)
        showErrorSnackBar("Failed to load locations")
    }
}

let _countsSeq = 0

export async function refreshLocationCounts(repoId) {
    if (!document.getElementById("locationList")) return

    const seq = ++_countsSeq
    const reloadSeqAtStart = _reloadSeq

    try {
        const response = await _fetchList(repoId)
        if (seq !== _countsSeq || reloadSeqAtStart !== _reloadSeq) return

        const container = document.getElementById("locationList")
        if (!container) return

        if (
            shapeOf(response.data) !== _renderedShape ||
            !_patchAssetCounts(response.data)
        ) {
            _render(response.data, repoId)
        }
    } catch (error) {
        if (seq !== _countsSeq || reloadSeqAtStart !== _reloadSeq) return

        console.error("Failed to refresh location counts", error)
        showErrorSnackBar("Failed to refresh location counts")
    }
}

let _viewedLocationId = null

export function setViewedLocation(locationId) {
    _viewedLocationId = locationId || null
    _applyViewedLocation()
}

export function expandLocationCategory(categoryId) {
    const nodeEl = _findCategoryNode(categoryId)
    if (nodeEl) {
        _setCategoryExpanded(nodeEl, true)
    }
}

function _fetchList(repoId) {
    return http.get(`/api/location/r/${repoId}/list`, {
        params: context.triagedVals(),
    })
}

let _renderedShape = null
let _heldExpandedIds = []

function _render(locations, repoId) {
    const container = document.getElementById("locationList")
    if (!container) return

    _renderedShape = shapeOf(locations)

    const expandedIds = [
        ..._heldExpandedIds,
        ..._getExpandedCategoryIds(container),
    ]
    const refocus = keepFocusWithin(container, [
        document.getElementById("locationActions"),
        document.getElementById("noLocations"),
    ])

    container.replaceChildren(..._buildNodes(locations, repoId))
    _ensureAddControls(repoId)
    _showAddControl(locations.length === 0)

    if (window.htmx) {
        htmx.process(container)
    }

    bindSearchTriggers(container)

    expandedIds.forEach(expandLocationCategory)
    const nowExpandedIds = _getExpandedCategoryIds(container)
    _heldExpandedIds = expandedIds.filter((id) => !nowExpandedIds.includes(id))

    _applyViewedLocation()

    refocus()
}

function _ensureAddControls(repoId) {
    const actionsEl = document.getElementById("locationActions")
    if (actionsEl.childElementCount > 0) return
    if (!context.holds(Const.permission.organize)) return

    const vals = context.viewVals()
    const liveVals = () => context.triagedVals()

    actionsEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addLocationBtn",
            label: "Add location",
            buttonClass: "action-button small",
            iconClass: "fas fa-plus",
            url: `/htmx/location/r/${repoId}/dialogs/add-location`,
            vals,
            liveVals,
            host: ModalHost.general,
        }),
    )
    actionsEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addCategoryBtn",
            label: "Add category",
            iconClass: "fas fa-plus",
            url: `/htmx/location/r/${repoId}/dialogs/add-category`,
            vals,
            buttonClass: "action-button small",
        }),
    )

    const noLocationsEl = document.getElementById("noLocations")
    noLocationsEl.appendChild(
        buildModalTriggerCtrl({
            triggerId: "addFirstLocationBtn",
            label: "Add your first location",
            buttonClass: "action-button primary",
            iconClass: "fas fa-plus",
            url: `/htmx/location/r/${repoId}/dialogs/add-location`,
            vals,
            liveVals,
            host: ModalHost.general,
        }),
    )

    if (window.htmx) {
        htmx.process(actionsEl)
        htmx.process(noLocationsEl)
    }
}

function _showAddControl(isEmpty) {
    document.getElementById("locationActions").hidden = isEmpty
    document.getElementById("noLocations").hidden = !isEmpty
}

function _patchAssetCounts(locations) {
    return locations
        .filter((location) => location.kind !== CATEGORY_KIND)
        .every((location) => {
            const el = document.getElementById(`location-count-${location.id}`)
            if (!el) return false

            setAssetCount(el, location.numOfAssets)
            return true
        })
}

function _getExpandedCategoryIds(container) {
    return [...container.querySelectorAll(`.location.category[${EXPANDED}]`)]
        .map((el) => el.dataset.locationId)
        .filter(Boolean)
}

function _applyViewedLocation() {
    const container = document.getElementById("locationList")
    if (!container) return

    container
        .querySelectorAll(`[${SCOPE_MARKER}]`)
        .forEach((el) => el.removeAttribute(SCOPE_MARKER))

    if (!_viewedLocationId) return

    document
        .getElementById(`location-${_viewedLocationId}`)
        ?.setAttribute(SCOPE_MARKER, "true")
}

function _findCategoryNode(categoryId) {
    const el = categoryId
        ? document.getElementById(`location-${categoryId}`)
        : null

    return el?.classList.contains("category") ? el : null
}

function _isExpanded(nodeEl) {
    return nodeEl.getAttribute(EXPANDED) === "true"
}

function _setCategoryExpanded(nodeEl, expanded) {
    const id = nodeEl.dataset.locationId
    const childrenEl = document.getElementById(`location-children-${id}`)
    const ctrlEl = document.getElementById(`location-expand-${id}`)
    if (!childrenEl || !ctrlEl) return

    if (expanded) {
        nodeEl.setAttribute(EXPANDED, "true")
    } else {
        nodeEl.removeAttribute(EXPANDED)
    }

    childrenEl.style.display = expanded ? "" : "none"
    ctrlEl.setAttribute("aria-expanded", String(expanded))
    ctrlEl.title = expanded ? "Hide locations" : "Show locations"
}

function _collapseCategory(nodeEl) {
    const id = nodeEl.dataset.locationId
    const childrenEl = document.getElementById(`location-children-${id}`)
    if (!childrenEl) return

    closeOpenContextMenu({
        reason: `category ${_nameOf(nodeEl)} collapsed`,
        within: childrenEl,
    })

    const focusWasInside = childrenEl.contains(document.activeElement)

    _setCategoryExpanded(nodeEl, false)

    if (focusWasInside) {
        document.getElementById(`location-expand-${id}`)?.focus()
    }

    console.debug(`Collapsed category ${_nameOf(nodeEl)}`)
}

function _bindExpandGesture(ctrlEl, categoryId) {
    ctrlEl.addEventListener("click", (event) => {
        event.preventDefault()

        if (!ctrlEl.isConnected || event.detail > 1) return

        const nodeEl = _findCategoryNode(categoryId)
        if (!nodeEl) return

        if (_isExpanded(nodeEl)) {
            _collapseCategory(nodeEl)
        } else {
            _setCategoryExpanded(nodeEl, true)
            console.debug(`Expanded category ${_nameOf(nodeEl)}`)
        }
    })
}

function _nameOf(nodeEl) {
    return (
        document.getElementById(`locationName-${nodeEl.dataset.locationId}`)
            ?.textContent ?? nodeEl.dataset.locationId
    )
}

function _buildNodes(locations, repoId) {
    const categoryIds = new Set(
        locations
            .filter((location) => location.kind === CATEGORY_KIND)
            .map((location) => location.id),
    )
    const childrenOf = new Map()
    locations.forEach((location) => {
        if (
            location.kind !== CATEGORY_KIND &&
            categoryIds.has(location.categoryId)
        ) {
            const siblings = childrenOf.get(location.categoryId) ?? []
            siblings.push(location)
            childrenOf.set(location.categoryId, siblings)
        }
    })

    const nodes = []
    locations.forEach((location) => {
        if (location.kind === CATEGORY_KIND) {
            nodes.push(
                _buildCategoryNode(
                    location,
                    childrenOf.get(location.id) ?? [],
                    repoId,
                ),
            )
        } else if (!categoryIds.has(location.categoryId)) {
            nodes.push(_buildLocationRow(location, repoId, false))
        }
    })

    return nodes
}

function _buildCategoryNode(category, children, repoId) {
    const nodeEl = document.createElement("div")
    nodeEl.className = "location category"
    nodeEl.id = `location-${category.id}`
    nodeEl.setAttribute(Const.attributes.locationId, category.id)
    nodeEl.setAttribute(Const.attributes.kind, category.kind)

    const controlsEl = document.createElement("div")
    controlsEl.className = "controls"
    controlsEl.appendChild(_buildMenuCtrl(category, repoId))

    const iconEl = _buildIconEl(category, "fa-layer-group")
    const nameEl = _buildNameEl(category)

    if (children.length > 0) {
        controlsEl.appendChild(_buildExpandCtrl(category, iconEl, nameEl))
    } else {
        controlsEl.appendChild(iconEl)
        controlsEl.appendChild(nameEl)
    }
    nodeEl.appendChild(controlsEl)
    if (category.isTriaged) {
        markTriagedRow(nodeEl, controlsEl, "Triaged Category")
    }

    if (children.length > 0) {
        const childrenEl = document.createElement("div")
        childrenEl.className = "children"
        childrenEl.id = `location-children-${category.id}`
        childrenEl.setAttribute(Const.attributes.locationId, category.id)
        childrenEl.style.display = "none"
        children.forEach((child) => {
            childrenEl.appendChild(_buildLocationRow(child, repoId, true))
        })
        nodeEl.appendChild(childrenEl)
    }

    return nodeEl
}

function _buildExpandCtrl(category, iconEl, nameEl) {
    const ctrlEl = document.createElement("button")
    ctrlEl.type = "button"
    ctrlEl.id = `location-expand-${category.id}`
    ctrlEl.className = "expand-ctrl"
    ctrlEl.setAttribute(Const.attributes.locationId, category.id)
    ctrlEl.setAttribute("aria-label", `Locations in ${category.name}`)
    ctrlEl.setAttribute("aria-controls", `location-children-${category.id}`)
    ctrlEl.setAttribute("aria-expanded", "false")
    ctrlEl.title = "Show locations"

    iconEl.setAttribute("aria-hidden", "true")
    ctrlEl.appendChild(iconEl)
    ctrlEl.appendChild(nameEl)
    _bindExpandGesture(ctrlEl, category.id)

    return ctrlEl
}

function _buildLocationRow(location, repoId, isChild) {
    const rowEl = document.createElement("div")
    rowEl.className = `location ${isChild ? "child" : "top-level"}`
    rowEl.id = `location-${location.id}`
    rowEl.setAttribute(Const.attributes.locationId, location.id)
    rowEl.setAttribute(Const.attributes.kind, location.kind)
    if (isChild) {
        rowEl.setAttribute(Const.attributes.categoryId, location.categoryId)
        rowEl.style.setProperty("--depth", 1)
    }

    const controlsEl = document.createElement("div")
    controlsEl.className = "controls dropzone"
    controlsEl.setAttribute(Const.attributes.locationId, location.id)

    const iconEl = _buildIconEl(location, "fa-map-marker-alt")
    const nameEl = _buildNameEl(location)
    _makeSearchTrigger(iconEl, location.id)
    _makeSearchTrigger(nameEl, location.id)

    controlsEl.appendChild(_buildMenuCtrl(location, repoId))
    if (isChild) {
        const traceEl = document.createElement("span")
        traceEl.className = "trace"
        controlsEl.appendChild(traceEl)
    }
    controlsEl.appendChild(iconEl)
    controlsEl.appendChild(nameEl)
    controlsEl.appendChild(
        buildAssetCountEl(
            `location-count-${location.id}`,
            location.numOfAssets,
        ),
    )

    rowEl.appendChild(controlsEl)
    if (location.isTriaged) {
        markTriagedRow(rowEl, controlsEl, "Triaged Location")
    }
    return rowEl
}

function _buildIconEl(location, glyphClass) {
    const iconEl = document.createElement("i")
    iconEl.className = `fas ${glyphClass} location-icon`
    return iconEl
}

function _buildNameEl(location) {
    const nameEl = document.createElement("span")
    nameEl.id = `locationName-${location.id}`
    nameEl.className = "location-name"
    nameEl.textContent = location.name
    return nameEl
}

function _makeSearchTrigger(el, locationId) {
    el.setAttribute("data-app-search", "click")
    el.setAttribute("data-app-search-location-id", locationId)
}

function _buildMenuCtrl(location, repoId) {
    if (!context.holds(Const.permission.organize)) {
        return buildNoMenuCell()
    }

    const isCategory = location.kind === CATEGORY_KIND
    const actions = [
        { label: "Rename", dialog: "rename-location" },
        { label: "Delete", dialog: "delete-location" },
    ]
    if (!isCategory) {
        actions.push({
            label: "Move to category",
            dialog: "move-location",
            liveVals: () => context.triagedVals(),
        })
    }

    return buildContextMenuCtrl({
        triggerId: `locationMenuCtrl-${location.id}`,
        panelId: `locationMenu-${location.id}`,
        ariaLabel: `Actions for ${isCategory ? "category" : "location"} ${location.name}`,
        entityAttr: Const.attributes.locationId,
        entityId: location.id,
        actions: actions.map(({ label, dialog, liveVals }) => ({
            label,
            url: `/htmx/location/r/${repoId}/dialogs/${dialog}`,
            vals: { id: location.id },
            liveVals,
        })),
    })
}
