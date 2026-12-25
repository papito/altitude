import { Const } from "../constants.js"

/**
 * Keep serialization order stable. Always send view, whose default must match
 * `Const.Search.View.DEFAULT` on the server.
 */
const DEFAULTS = {
    view: Const.views.repository,
    folderId: null,
    personId: null,
    albumId: null,
    locationId: null,
    peopleMatch: null,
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

/** The parameters only the advanced search panel sets */
const PANEL_FILTERS = [
    "describe",
    "peopleMatch",
    "takenFrom",
    "takenTo",
    "importedFrom",
    "importedTo",
]

const FILTERS = ["q", "folderId", "personId", "locationId", ...PANEL_FILTERS]

const FILTER_RESETS = ["albumId", "subset", "bbox"]

/** The server refuses the map layout beside a description; the store keeps it for the search after */
const DESCRIBED_UNSENT = ["layout"]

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
}

// These limits mirror the whole numbers the server accepts.
const NUMBER_RANGES = {
    rpp: { min: 1, max: Const.search.maxRpp },
}

/** The repository view with its triaged assets beside the sorted ones, or without them */
const TRIAGED = { shown: "true", hidden: "false" }

// Keep the allowed values in sync with SearchRequestParser.
const ALLOWED_VALUES = {
    subset: Object.values(Const.search.subsets),
    peopleMatch: Object.values(Const.search.peopleMatch),
    triaged: Object.values(TRIAGED),
}

const TEXT_LENGTHS = {
    describe: Const.search.maxDescriptionLength,
}

/** ISO dates (`2024-06-01`) */
const DATE_PARAMS = ["takenFrom", "takenTo", "importedFrom", "importedTo"]

const DATE_RANGES = [
    ["takenFrom", "takenTo"],
    ["importedFrom", "importedTo"],
]

/** One ID or several, separated by commas, at most `Const.search.maxIds` of them */
export const ID_LISTS = ["personId", "locationId"]

const PARAM_NAMES = Object.keys(DEFAULTS)

/**
 * What names something of a Feature, which the server refuses while the Library has that Feature off
 * (`SearchRequestParser.featuresOf`): the Feature, the parameter, and its value where that alone does
 */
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

/**
 * URL values override stored preferences for this search. Seeding leaves those preferences intact. A link from before a
 * Feature was turned off opens without what it named of it.
 */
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

// Apply the refusals in SearchRequestParser to URL and widget input before sending a request.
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
    return params.q !== null || hasPanelFilter(params)
}

/** What only the advanced search panel sets */
function hasPanelFilter(params) {
    return (
        params.describe !== null ||
        DATE_PARAMS.some((name) => params[name] !== null) ||
        ID_LISTS.some((name) => idsOf(params[name]).length > 1)
    )
}

// Match the server's combined-filter rules in SearchRequestParser and SearchResultsController.isFiltered.
function combinesFilters(params) {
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

/** Use the tab's filter first. Browse shows triaged items when there is no stored choice. */
export function rememberedTriaged() {
    const triaged = localStorage.getItem(Const.localStore.showTriaged)

    return (
        tabTriaged() ??
        (ALLOWED_VALUES.triaged.includes(triaged) ? triaged : TRIAGED.shown)
    )
}

// Remember when the tab has already adopted the browser preference.
const TAB_FOLLOWS_BROWSER = "browser"

function tabTriaged() {
    const triaged = sessionStorage.getItem(Const.sessionStore.showTriaged)

    return ALLOWED_VALUES.triaged.includes(triaged) ? triaged : null
}

// A URL can set the tab preference on its first page only.
function adoptTabTriaged(search, seeded) {
    if (sessionStorage.getItem(Const.sessionStore.showTriaged) !== null) {
        return
    }

    const named = normalize(
        "triaged",
        new URLSearchParams(search || "").get("triaged"),
    )
    // A filter named in another view is dropped from the seeded search, so it is no choice
    const adopted =
        named !== null && seeded.triaged === named ? named : TAB_FOLLOWS_BROWSER

    sessionStorage.setItem(Const.sessionStore.showTriaged, adopted)
}

// Leave an unset filter alone so Guests and views outside Browse can omit it.
function withRememberedTriaged(params) {
    return params.triaged === null
        ? params
        : { ...params, triaged: rememberedTriaged() }
}

// A change of place drops the temporary triage filter unless the change explicitly supplies one.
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

    const settled = withoutRefusedCombinations(next)
    const looksElsewhere =
        !changed.includes("triaged") && changed.some((name) => name in CLEARS)

    return looksElsewhere ? withRememberedTriaged(settled) : settled
}

/**
 * A panel submission keeps its own triage choice for the search. Removing the last filter without
 * a new choice restores the remembered setting. Keep the sort when the description stays the same.
 */
export function applySearchFilters(current, filters) {
    const next = { ...current }
    const picks = "view" in filters

    FILTERS.forEach((name) => {
        next[name] = normalize(name, filters[name])
    })
    if (next.describe !== null && next.describe !== current.describe) {
        next.sort = Const.search.sortSimilarity
    }
    FILTER_RESETS.forEach((name) => {
        next[name] = DEFAULTS[name]
    })

    if (picks) {
        next.view = normalize("view", filters.view)
        next.triaged = normalize("triaged", filters.triaged)
    } else if (next.view === Const.views.trashbin) {
        next.view = DEFAULTS.view
    }

    const settled = withoutRefusedCombinations(next)

    return !picks && countSearchFilters(settled) === 0
        ? withRememberedTriaged(settled)
        : settled
}

export function searchFiltersOf(params) {
    return Object.fromEntries(FILTERS.map((name) => [name, params[name]]))
}

/** Each date range counts once, and so do the people and the Locations however many are chosen */
export function countSearchFilters(params) {
    return [
        params.describe,
        params.q,
        params.folderId,
        params.personId,
        params.locationId,
        ...DATE_RANGES.map(([from, to]) => params[from] ?? params[to]),
    ].filter((value) => value !== null).length
}

/** Transient overrides such as the page cursor belong to this request alone. */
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

// A map total covers the entire search. The bounding box only limits the crowded-pin panel.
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

        // Read the URL once on page load. Later it bookmarks the store.
        seedFromLocation(search = window.location.search, options = {}) {
            const seeded = seedSearchParams(search, options)

            if (options.seesTriaged) {
                adoptTabTriaged(search, seeded)
            }

            Object.assign(this, seeded)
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

        /** A null destination removes the ID. The map area belongs to the original search. */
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

        filters() {
            return searchFiltersOf(this.snapshot())
        },

        /** None for a search of several people, whose assets a correction of one Face does not sort */
        viewedPersonId() {
            return oneIdOf(this.personId)
        },

        /** A described search is on the grid, whatever layout the store keeps for the search after it */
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

        // Use the fragment's query because the store can already hold a newer search.
        resultsLanded(query) {
            this.shown = shownParamsOf(query)
        },

        /** Parameters behind the visible total, including while a newer request is pending or has failed. */
        shownParams() {
            return { ...this.shown }
        },

        /** The query of a request about the visible results: their search, then what the request adds to it */
        shownQueryString(additions = {}) {
            return new URLSearchParams({
                ...this.shown,
                ...additions,
            }).toString()
        },

        // The same search always serializes its parameters in the same order.
        shows(search) {
            return JSON.stringify(search) === JSON.stringify(this.shown)
        },

        /** Tree counts apply only to a Browse grid narrowed at most to a folder and using the same triage setting. */
        showsWholeFolder() {
            const shown = paramsOf(this.shown)

            return (
                // Before the first results it has none, which its default would hide
                this.shown.view === Const.views.repository &&
                shown.layout === Const.search.layout.grid &&
                shown.triaged === this.triaged &&
                elsewhere("folderId").every(
                    (name) => shown[name] === DEFAULTS[name],
                )
            )
        },

        // Compare the queries before resetting so an open crowded-pin panel can keep its area.
        returnToShown() {
            const shown = paramsOf(this.shown)
            const asked = paramsOf(shownParamsOf(this.toQueryString()))

            if (PARAM_NAMES.some((name) => shown[name] !== asked[name])) {
                Object.assign(this, shown)
            }
        },

        shownAlbumId() {
            return this.shown.albumId ?? null
        },

        /** Removal needs a single Location from the visible results. */
        shownLocationId() {
            return oneIdOf(this.shown.locationId)
        },

        // Sequence grouping is only available in Triage. The new tab adopts triaged=true.
        allResultsQueryString() {
            return this.toQueryString({
                view: Const.views.repository,
                triaged: TRIAGED.shown,
                groupBy: null,
                groupDirection: null,
            })
        },

        // Keep the flag in sync with the server, which shows triaged items only for triaged=true.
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

// Normalize supported inputs from hand-edited URLs. Sort, layout, grouping and bbox still rely on server validation.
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
        const ids = [...new Set(idsOf(value))].slice(0, Const.search.maxIds)
        return ids.join(",") || DEFAULTS[name]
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
