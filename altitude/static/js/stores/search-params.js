import { Const } from "../constants.js"

const DEFAULTS = {
    view: Const.views.repository,
    folderId: null,
    personId: null,
    albumId: null,
    locationId: null,
    peopleMatch: null,
    fieldValues: null,
    takenFrom: null,
    takenTo: null,
    importedFrom: null,
    importedTo: null,
    subset: null,
    q: null,
    describe: null,
    bbox: null,
    triaged: null,
    layout: Const.search.layout.grid,
    sort: null,
    groupBy: null,
    groupDirection: null,
    rpp: null,
}

const PLACES = ["folderId", "personId", "albumId", "locationId", "subset"]

const SUBSETS_WITHOUT = {
    folderId: Const.search.subsets.noFolder,
    personId: Const.search.subsets.unknownPeople,
    locationId: Const.search.subsets.noLocation,
}

const PANEL_FILTERS = [
    "describe",
    "peopleMatch",
    "fieldValues",
    "takenFrom",
    "takenTo",
    "importedFrom",
    "importedTo",
]

const FILTERS = ["q", "folderId", "personId", "locationId", ...PANEL_FILTERS]

const CHIP_FILTERS = [...FILTERS, "albumId", "subset"]

const DESCRIBED_UNSENT = ["layout"]

const ARRANGEMENT = ["layout", "sort", "groupBy", "groupDirection", "rpp"]

const elsewhere = (place) => [
    ...PLACES.filter((name) => name !== place),
    ...PANEL_FILTERS,
    "bbox",
    "q",
]

const CLEARS = {
    view: [...elsewhere(), "triaged"],
    folderId: elsewhere("folderId"),
    personId: elsewhere("personId"),
    albumId: elsewhere("albumId"),
    locationId: elsewhere("locationId"),
    subset: elsewhere("subset"),
    q: [...PLACES, ...PANEL_FILTERS, "bbox"],
    describe: [
        ...PLACES,
        ...PANEL_FILTERS.filter((name) => name !== "describe"),
        "bbox",
        "q",
    ],
}

const NUMBER_RANGES = {
    rpp: { min: 1, max: Const.search.maxRpp },
}

const TRIAGED = { shown: "true", hidden: "false" }

const ALLOWED_VALUES = {
    subset: Object.values(Const.search.subsets),
    peopleMatch: Object.values(Const.search.peopleMatch),
    triaged: Object.values(TRIAGED),
}

const TEXT_LENGTHS = {
    describe: Const.search.maxDescriptionLength,
}

const DATE_PARAMS = ["takenFrom", "takenTo", "importedFrom", "importedTo"]

const DATE_RANGES = [
    ["takenFrom", "takenTo"],
    ["importedFrom", "importedTo"],
]

const ID_LISTS = ["personId", "locationId"]

const FIELD_VALUE = /^[^:]+:[^:]+$/

const PARAM_NAMES = Object.keys(DEFAULTS)

const FEATURE_PARAMS = [
    [Const.features.triage, "view", Const.views.triage],
    [Const.features.triage, "subset"],
    [Const.features.folders, "folderId"],
    [Const.features.folders, "subset", Const.search.subsets.noFolder],
    [Const.features.albums, "albumId"],
    [Const.features.locations, "locationId"],
    [Const.features.locations, "subset", Const.search.subsets.noLocation],
    [Const.features.people, "personId"],
    [Const.features.people, "subset", Const.search.subsets.unknownPeople],
]

export function seedSearchParams(
    search,
    { seesTriaged = false, hasFeature = () => true } = {},
) {
    const urlParams = new URLSearchParams(search || "")
    const seeded = { ...DEFAULTS, layout: rememberedLayout() }

    PARAM_NAMES.forEach((name) => {
        if (urlParams.has(name)) {
            seeded[name] = normalize(name, urlParams.get(name))
        }
    })

    FEATURE_PARAMS.forEach(([feature, name, value = seeded[name]]) => {
        if (!hasFeature(feature) && seeded[name] === value) {
            seeded[name] = DEFAULTS[name]
        }
    })

    if (seesTriaged) {
        seeded.triaged ??= rememberedTriaged()
    }

    return withoutRefusedCombinations(seeded)
}

function withoutRefusedCombinations(params) {
    DATE_RANGES.forEach(([from, to]) => {
        if (
            params[from] !== null &&
            params[to] !== null &&
            params[from] > params[to]
        ) {
            params[from] = DEFAULTS[from]
            params[to] = DEFAULTS[to]
        }
    })

    if (idsOf(params.personId).length < 2) {
        params.peopleMatch = DEFAULTS.peopleMatch
    }

    if (combinesFilters(params)) {
        params.albumId = DEFAULTS.albumId
        params.subset = DEFAULTS.subset
    }

    if (searchesOutsideTrash(params) && params.view === Const.views.trashbin) {
        params.view = DEFAULTS.view
    }

    if (params.describe !== null) {
        params.bbox = DEFAULTS.bbox
    }

    if (
        (params.q === null && params.sort === Const.search.sortRelevance) ||
        (params.describe === null &&
            params.sort === Const.search.sortSimilarity)
    ) {
        params.sort = DEFAULTS.sort
    }

    if (params.view !== Const.views.repository) {
        params.triaged = DEFAULTS.triaged
    }

    return params
}

function searchesOutsideTrash(params) {
    return (
        params.q !== null ||
        params.fieldValues !== null ||
        hasPanelFilter(params)
    )
}

function hasPanelFilter(params) {
    return (
        params.describe !== null ||
        DATE_PARAMS.some((name) => params[name] !== null) ||
        ID_LISTS.some((name) => idsOf(params[name]).length > 1)
    )
}

export function combinesFilters(params) {
    const places = [
        params.q,
        params.folderId,
        params.personId,
        params.locationId,
    ].filter((value) => value !== null)

    return hasPanelFilter(params) || places.length > 1
}

export function idsOf(value) {
    return value ? String(value).split(",").filter(Boolean) : []
}

const fieldIdOf = (pick) => pick.split(":")[0]

function listOf(items, max) {
    return [...new Set(items)].slice(0, max).join(",") || null
}

function oneIdOf(value) {
    const ids = idsOf(value)
    return ids.length === 1 ? ids[0] : null
}

function rememberedLayout() {
    const layout = localStorage.getItem(Const.localStore.resultsLayout)

    return Object.values(Const.search.layout).includes(layout)
        ? layout
        : DEFAULTS.layout
}

export function rememberedTriaged() {
    const triaged = localStorage.getItem(Const.localStore.showTriaged)

    return (
        tabTriaged() ??
        (ALLOWED_VALUES.triaged.includes(triaged) ? triaged : TRIAGED.shown)
    )
}

const TAB_FOLLOWS_BROWSER = "browser"

function tabTriaged() {
    const triaged = sessionStorage.getItem(Const.sessionStore.showTriaged)

    return ALLOWED_VALUES.triaged.includes(triaged) ? triaged : null
}

function adoptTabTriaged(search, seeded) {
    if (sessionStorage.getItem(Const.sessionStore.showTriaged) !== null) {
        return
    }

    const named = normalize(
        "triaged",
        new URLSearchParams(search || "").get("triaged"),
    )
    const adopted =
        named !== null && seeded.triaged === named ? named : TAB_FOLLOWS_BROWSER

    sessionStorage.setItem(Const.sessionStore.showTriaged, adopted)
}

function withRememberedTriaged(params) {
    return params.triaged === null
        ? params
        : { ...params, triaged: rememberedTriaged() }
}

function sortByNewDescription(next, current) {
    if (next.describe !== null && next.describe !== current.describe) {
        next.sort = Const.search.sortSimilarity
    }
}

export function applySearchParamChanges(current, changes) {
    const changed = Object.keys(changes).filter((name) =>
        PARAM_NAMES.includes(name),
    )

    if (changed.length === 0) {
        return { ...current }
    }

    const next = { ...current }

    changed.forEach((name) => {
        next[name] = normalize(name, changes[name])
        ;(CLEARS[name] || []).forEach((cleared) => {
            next[cleared] = DEFAULTS[cleared]
        })
    })

    sortByNewDescription(next, current)

    const settled = withoutRefusedCombinations(next)
    const looksElsewhere =
        !changed.includes("triaged") && changed.some((name) => name in CLEARS)

    return looksElsewhere ? withRememberedTriaged(settled) : settled
}

export function applySearchFilters(current, filters) {
    const next = { ...current }
    const picks = "view" in filters

    CHIP_FILTERS.forEach((name) => {
        next[name] = normalize(name, filters[name])
    })
    next.bbox = DEFAULTS.bbox
    sortByNewDescription(next, current)

    if (picks) {
        next.view = normalize("view", filters.view)
        next.triaged = normalize("triaged", filters.triaged)
    } else if (next.view === Const.views.trashbin) {
        next.view = DEFAULTS.view
    }

    const settled = withoutRefusedCombinations(next)
    const isFiltered = CHIP_FILTERS.some((name) => settled[name] !== null)

    return picks || isFiltered ? settled : withRememberedTriaged(settled)
}

export function searchFiltersOf(params) {
    return Object.fromEntries(FILTERS.map((name) => [name, params[name]]))
}

export function countSearchFilters(params) {
    const pickedFields = new Set(idsOf(params.fieldValues).map(fieldIdOf))

    return [
        params.describe,
        params.q,
        params.folderId,
        params.personId,
        params.locationId,
        ...DATE_RANGES.map(([from, to]) => params[from] ?? params[to]),
        ...pickedFields,
    ].filter((value) => value !== null).length
}

export function serializeSearchParams(params, overrides = {}) {
    const query = new URLSearchParams()
    const effective = (name) =>
        name in overrides ? overrides[name] : params[name]
    const isDescribed = !isOmitted("describe", effective("describe"))
    PARAM_NAMES.forEach((name) => {
        const value = effective(name)

        if (
            isOmitted(name, value) ||
            (isDescribed && DESCRIBED_UNSENT.includes(name))
        ) {
            return
        }

        query.set(name, String(value))
    })

    Object.entries(overrides).forEach(([name, value]) => {
        if (
            PARAM_NAMES.includes(name) ||
            value === null ||
            value === undefined ||
            value === false
        ) {
            return
        }

        query.set(name, String(value))
    })

    return query.toString()
}

function shownParamsOf(query) {
    const params = Object.fromEntries(new URLSearchParams(query))

    if (params.layout === Const.search.layout.map) {
        delete params.bbox
    }

    return params
}

function paramsOf(texts) {
    return Object.fromEntries(
        PARAM_NAMES.map((name) => [name, normalize(name, texts[name])]),
    )
}

export function createSearchParamsStore() {
    return {
        ...DEFAULTS,

        shown: {},

        seeded: {},

        seedFromLocation(search = window.location.search, options = {}) {
            const seeded = seedSearchParams(search, options)

            if (options.seesTriaged) {
                adoptTabTriaged(search, seeded)
            }

            Object.assign(this, seeded, { seeded })
        },

        merge(changes) {
            const next = applySearchParamChanges(this.snapshot(), changes)

            if (next.layout !== this.layout) {
                localStorage.setItem(
                    Const.localStore.resultsLayout,
                    next.layout,
                )
            }

            if (
                "triaged" in changes &&
                next.triaged !== this.triaged &&
                next.triaged !== null
            ) {
                localStorage.setItem(Const.localStore.showTriaged, next.triaged)
                sessionStorage.setItem(
                    Const.sessionStore.showTriaged,
                    TAB_FOLLOWS_BROWSER,
                )
            }

            Object.assign(this, next)
        },

        replaceFilters(filters) {
            Object.assign(this, applySearchFilters(this.snapshot(), filters))
        },

        names(param, id) {
            return idsOf(this[param]).includes(id)
        },

        replaceId(param, fromId, toId) {
            const ids = idsOf(this[param])
                .map((id) => (id === fromId ? toId : id))
                .filter(Boolean)

            Object.assign(
                this,
                withoutRefusedCombinations({
                    ...this.snapshot(),
                    [param]: [...new Set(ids)].join(",") || null,
                    bbox: DEFAULTS.bbox,
                }),
            )
        },

        toggleFieldValue(pick) {
            const picks = idsOf(this.fieldValues)
            const next = picks.includes(pick)
                ? picks.filter((other) => other !== pick)
                : [
                      ...picks.filter(
                          (other) => fieldIdOf(other) !== fieldIdOf(pick),
                      ),
                      pick,
                  ]

            if (next.length > Const.search.maxFieldValues) {
                return false
            }

            this.merge({ fieldValues: next.join(",") })
            return true
        },

        filters() {
            return searchFiltersOf(this.snapshot())
        },

        viewedPersonId() {
            return oneIdOf(this.personId)
        },

        showsMap() {
            return (
                this.describe === null &&
                this.layout === Const.search.layout.map
            )
        },

        filterCount() {
            return countSearchFilters(this.snapshot())
        },

        snapshot() {
            const params = {}
            PARAM_NAMES.forEach((name) => {
                params[name] = this[name]
            })
            return params
        },

        toQueryString(overrides = {}) {
            return serializeSearchParams(this.snapshot(), overrides)
        },

        resultsLanded(query) {
            this.shown = shownParamsOf(query)
        },

        shownParams() {
            return { ...this.shown }
        },

        shownQueryString(additions = {}) {
            return new URLSearchParams({
                ...this.shown,
                ...additions,
            }).toString()
        },

        hasResults() {
            return Object.keys(this.shown).length > 0
        },

        queryStringToCount() {
            const search = this.hasResults()
                ? this.shownParams()
                : shownParamsOf(this.toQueryString())
            ARRANGEMENT.forEach((name) => delete search[name])
            return new URLSearchParams(search).toString()
        },

        shows(search) {
            return JSON.stringify(search) === JSON.stringify(this.shown)
        },

        showsBy(param) {
            const { q, subset } = this.shown

            return Boolean(
                q ||
                this.shown[param] ||
                (subset && subset === SUBSETS_WITHOUT[param]),
            )
        },

        showsWholeFolder() {
            const shown = paramsOf(this.shown)

            return (
                this.shown.view === Const.views.repository &&
                shown.layout === Const.search.layout.grid &&
                shown.triaged === this.triaged &&
                elsewhere("folderId").every(
                    (name) => shown[name] === DEFAULTS[name],
                )
            )
        },

        returnToShown() {
            if (!this.hasResults()) {
                Object.assign(this, this.seeded)
                return
            }

            const shown = paramsOf(this.shown)
            const asked = paramsOf(shownParamsOf(this.toQueryString()))

            if (PARAM_NAMES.some((name) => shown[name] !== asked[name])) {
                Object.assign(this, shown)
            }
        },

        shownAlbumId() {
            return this.shown.albumId ?? null
        },

        shownLocationId() {
            return oneIdOf(this.shown.locationId)
        },

        leavesShownLocations(locationId) {
            const shownIds = idsOf(this.shown.locationId)
            return shownIds.length > 0 && !shownIds.includes(locationId)
        },

        isGroupedByLocation() {
            return this.shown.groupBy === "location"
        },

        shownFieldValues() {
            return idsOf(this.shown.fieldValues)
        },

        allResultsQueryString() {
            return this.toQueryString({
                view: Const.views.repository,
                triaged: TRIAGED.shown,
                groupBy: null,
                groupDirection: null,
            })
        },

        showsTriaged() {
            return this.triaged === TRIAGED.shown
        },
    }
}

function isOmitted(name, value) {
    if (value === null || value === undefined || value === "") {
        return true
    }

    return name !== "view" && value === DEFAULTS[name]
}

function normalize(name, value) {
    if (value === null || value === undefined || value === "") {
        return DEFAULTS[name]
    }

    if (name in NUMBER_RANGES) {
        const num = Number(value)
        const { min, max } = NUMBER_RANGES[name]
        return Number.isInteger(num) && num >= min && num <= max
            ? num
            : DEFAULTS[name]
    }

    if (name in ALLOWED_VALUES) {
        return ALLOWED_VALUES[name].includes(String(value))
            ? String(value)
            : DEFAULTS[name]
    }

    if (DATE_PARAMS.includes(name)) {
        return isIsoDate(String(value)) ? String(value) : DEFAULTS[name]
    }

    if (name in TEXT_LENGTHS) {
        const text = String(value).trim()
        return text !== "" && text.length <= TEXT_LENGTHS[name]
            ? text
            : DEFAULTS[name]
    }

    if (ID_LISTS.includes(name)) {
        return listOf(idsOf(value), Const.search.maxIds)
    }

    if (name === "fieldValues") {
        const picks = idsOf(value).filter((pick) => FIELD_VALUE.test(pick))
        return listOf(picks, Const.search.maxFieldValues)
    }

    return String(value)
}

function isIsoDate(value) {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) {
        return false
    }

    const day = new Date(`${value}T00:00:00Z`)
    return !Number.isNaN(day.getTime()) && day.toISOString().startsWith(value)
}
