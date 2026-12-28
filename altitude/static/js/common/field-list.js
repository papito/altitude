import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { http } from "../http/client.js"
import { leaveSelection } from "../search-results/leave-selection.js"
import { isSearchOut, runSearch } from "../search-results/search.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import { keepFocusWithin } from "./focus.js"
import { dropRepeat } from "./held-key.js"
import { showErrorSnackBar, showWarningSnackBar } from "./snackbar.js"
import { readStoredObject, writeStoredFields } from "./stored-state.js"

const EXPANDED = Const.attributes.expanded

const STALE_COUNTS_MS = 300

let _fields = []

let _askedSearch = null
let _landedSearch = null
let _isReading = false

export function openFieldList() {
    _render()
    _readAgain()
}

export function showFieldsOfResults() {
    const landedSearch = _searchParams().shownQueryString()
    const isSameSearch = landedSearch === _landedSearch
    _landedSearch = landedSearch
    _paint()
    if (isSameSearch) {
        _readAgain()
    } else {
        _readCounts()
    }
}

export function refreshFieldCounts() {
    _askedSearch = null
    _readCounts()
}

export function refreshFieldCountsBy(param) {
    if (_searchParams().showsBy(param)) {
        refreshFieldCounts()
    }
}

function _readAgain() {
    if (!_isReading) {
        _askedSearch = null
    }
    _readCounts()
}

async function _readCounts() {
    if (_isReading) return

    _isReading = true
    const clearing = setTimeout(_dropCounts, STALE_COUNTS_MS)
    let isOvertaken = true
    while (isOvertaken && _listEl() && _askedSearch !== _searchToCount()) {
        isOvertaken = await _read()
    }
    clearTimeout(clearing)
    _isReading = false
}

async function _read() {
    const search = _searchToCount()
    const isLatest = () =>
        _askedSearch === search && _searchToCount() === search

    _askedSearch = search
    try {
        const { data } = await http.get(
            `/api/custom-field/r/${context.getRepoId()}/list?${search}`,
        )
        if (isLatest()) {
            _show(data)
            if (_lacksCounts(data) && !_isDescribed(search)) {
                _askedSearch = null
            }
            return false
        }
        if (_fields.length === 0) {
            _show(_withoutCounts(data))
        }
    } catch (error) {
        if (isLatest()) {
            _askedSearch = null
            _reportFailure(error)
            _dropCounts()
            return false
        }
    }
    _askedSearch = null
    return true
}

function _reportFailure(error) {
    const failure =
        _fields.length === 0
            ? "Failed to load fields"
            : "Failed to refresh field counts"
    console.error(failure, error)
    if (!isSearchOut()) {
        showErrorSnackBar(failure)
    }
}

const _listEl = () => document.getElementById("fieldList")

const _searchParams = () => Alpine.store(Const.state.searchParams)

const _searchToCount = () => _searchParams().queryStringToCount()

const _isDescribed = (search) => new URLSearchParams(search).has("describe")

const _dropCounts = () => _show(_withoutCounts(_fields))

const _lacksCounts = (fields) =>
    fields.some(({ values }) =>
        values.some(({ numOfAssets }) => numOfAssets === null),
    )

const _withoutCounts = (fields) =>
    fields.map((field) => ({
        ...field,
        values: field.values.map((value) => ({ ...value, numOfAssets: null })),
    }))

export function offeredBy(el) {
    const fieldId = el
        .closest(`[${Const.attributes.customFieldId}]`)
        .getAttribute(Const.attributes.customFieldId)
    const field = _fields.find(({ id }) => id === fieldId)
    const valueId = el
        .closest(`[${Const.attributes.valueId}]`)
        ?.getAttribute(Const.attributes.valueId)

    return { field, value: field.values.find(({ id }) => id === valueId) }
}

export function openField(fieldEl) {
    _setExpanded(fieldEl, true)
}

function _show(fields) {
    const isSame = shapeOf(fields) === shapeOf(_fields)
    _fields = fields
    if (isSame) {
        _paint()
    } else {
        _render()
    }
}

function _render() {
    const listEl = _listEl()
    if (!listEl) return

    const repoId = context.getRepoId()
    const refocus = keepFocusWithin(listEl)

    listEl.replaceChildren(..._buildGroups(repoId))
    _paint()
    refocus({ preventScroll: true })
}

function _paint() {
    if (!_listEl()) return

    const picks = _searchParams().shownFieldValues()

    for (const field of _fields) {
        for (const value of field.values) {
            const isPicked = picks.includes(_pickOf(field, value))
            const isDimmed = value.numOfAssets === 0 && !isPicked
            const valueEl = document.getElementById(_valueId(field, value))
            valueEl.setAttribute("aria-pressed", String(isPicked))
            valueEl.setAttribute("aria-disabled", String(isDimmed))
            setAssetCount(
                document.getElementById(_countId(field, value)),
                value.numOfAssets,
            )
        }
    }
}

const _pickOf = (field, value) => `${field.id}:${value.id}`

const _nameId = (field) => `customFieldName-${field.id}`

const _valueId = (field, value) => `fieldValue-${field.id}-${value.id}`

const _countId = (field, value) => `fieldValueCount-${field.id}-${value.id}`

function _closedIds(repoId) {
    const ids = readStoredObject(Const.localStore.closedFields)[repoId]
    return Array.isArray(ids) ? ids : []
}

function _setExpanded(fieldEl, isExpanded) {
    fieldEl.toggleAttribute(EXPANDED, isExpanded)
    fieldEl.querySelector(".values").hidden = !isExpanded
    fieldEl
        .querySelector(".expand-ctrl")
        .setAttribute("aria-expanded", String(isExpanded))
}

function _toggle(fieldEl, field, repoId) {
    const isExpanded = !fieldEl.hasAttribute(EXPANDED)
    _setExpanded(fieldEl, isExpanded)

    const others = _closedIds(repoId).filter((id) => id !== field.id)
    writeStoredFields(Const.localStore.closedFields, {
        [repoId]: isExpanded ? others : [...others, field.id],
    })
}

function _buildGroups(repoId) {
    const canTag = context.holds(Const.permission.editMetadata)

    return [
        {
            id: "discoverFields",
            icon: "compass",
            title: canTag ? "Tag & Discover" : "Discover",
            help: canTag
                ? "Click a value to search by it. To add a tag, drag/drop in either direction (one photo or many)."
                : "Click a value to search by it.",
            fields: _fields.filter((field) => !field.takesAnyValue),
        },
        {
            id: "tagFields",
            icon: "tag",
            title: "Tag",
            help: "Drag photos onto a field, then type the value.",
            fields: _fields.filter((field) => field.takesAnyValue),
        },
    ]
        .filter(({ fields }) => fields.length > 0)
        .map((group) => _buildGroup(group, repoId))
}

function _buildGroup({ id, icon, title, help, fields }, repoId) {
    const closedIds = _closedIds(repoId)

    const titleEl = _build("h2", "title")
    titleEl.id = `${id}Title`
    const iconEl = _build("i", `fas fa-${icon}`)
    iconEl.setAttribute("aria-hidden", "true")
    titleEl.append(iconEl, _build("span", "", title))

    const groupEl = _build("section", "field-group")
    groupEl.id = id
    groupEl.setAttribute("aria-labelledby", titleEl.id)
    groupEl.append(
        titleEl,
        _build("p", "help", help),
        ...fields.map((field) =>
            _buildField(field, !closedIds.includes(field.id), repoId),
        ),
    )
    return groupEl
}

function _buildField(field, isExpanded, repoId) {
    const fieldEl = _build("div", "field")
    fieldEl.setAttribute(Const.attributes.customFieldId, field.id)

    const controlsEl = _build("div", "controls")
    const dotEl = _build("span", "custom-field-dot")
    dotEl.setAttribute("aria-hidden", "true")
    _tint(dotEl, field)
    const nameEl = _build("span", "name", field.name)
    nameEl.id = _nameId(field)
    fieldEl.append(controlsEl)

    if (field.values.length === 0) {
        controlsEl.append(dotEl, nameEl)
        if (field.takesAnyValue) {
            controlsEl.classList.add("dropzone")
            controlsEl.append(_verbEl(field, "…"))
        } else {
            controlsEl.append(_build("span", "note", "No Presets"))
        }
        return fieldEl
    }

    const valuesEl = _build("div", "values")
    valuesEl.id = `customFieldValues-${field.id}`
    valuesEl.append(...field.values.map((value) => _buildValue(field, value)))

    const expandEl = _build("button", "expand-ctrl")
    expandEl.type = "button"
    expandEl.id = `customFieldExpand-${field.id}`
    expandEl.setAttribute("aria-controls", valuesEl.id)
    expandEl.append(_build("i", "fas fa-caret-right"), dotEl, nameEl)
    expandEl.addEventListener("click", () => _toggle(fieldEl, field, repoId))
    controlsEl.append(expandEl)
    fieldEl.append(valuesEl)
    _setExpanded(fieldEl, isExpanded)

    return fieldEl
}

function _buildValue(field, value) {
    const rowEl = _build("div", "value")
    rowEl.setAttribute(Const.attributes.valueId, value.id)

    const valueEl = _build("button", "custom-field-value")
    valueEl.type = "button"
    valueEl.id = _valueId(field, value)
    valueEl.setAttribute(
        "aria-labelledby",
        `${_nameId(field)} ${valueEl.id} ${_countId(field, value)}`,
    )
    _tint(valueEl, field)
    valueEl.append(_build("span", "name", value.label))
    valueEl.addEventListener("keydown", dropRepeat)
    valueEl.addEventListener("click", () => {
        if (valueEl.getAttribute("aria-disabled") !== "true") {
            leaveSelection(() => _togglePick(_pickOf(field, value)))
        }
    })

    if (context.holds(Const.permission.editMetadata)) {
        rowEl.classList.add("dropzone")
        valueEl.classList.add("drag-drop", "draggable")
    }

    rowEl.append(
        valueEl,
        buildAssetCountEl(_countId(field, value), value.numOfAssets),
        _verbEl(field, ""),
    )
    return rowEl
}

function _togglePick(pick) {
    const searchParams = _searchParams()

    if (!isSearchOut()) {
        searchParams.returnToShown()
    }

    if (searchParams.toggleFieldValue(pick)) {
        runSearch()
    } else {
        showWarningSnackBar(
            `At most ${Const.search.maxFieldValues} Field values in one search`,
        )
    }
}

const _verbEl = (field, after) =>
    _build("span", "verb", `${field.isMultiple ? "Add" : "Set"}${after}`)

function _tint(el, field) {
    if (field.color) {
        el.setAttribute(Const.attributes.fieldColor, field.color)
    }
}

function _build(tag, className, text = "") {
    const el = document.createElement(tag)
    el.className = className
    el.textContent = text
    return el
}
