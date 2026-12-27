import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

const SCOPE_PARAMS = [
    "view",
    "folderId",
    "personId",
    "albumId",
    "locationId",
    "peopleMatch",
    "fieldValues",
    "takenFrom",
    "takenTo",
    "importedFrom",
    "importedTo",
    "subset",
    "q",
]

const MAX_REMEMBERED_VIEWS = 50

const STORE_DELAY_MS = 500

let rememberedViews = null

let storeTimer = null

let displayedView = null

export function currentScopeFingerprint() {
    const params = Alpine.store(Const.state.searchParams)

    return JSON.stringify([
        window.ctx.getRepoId(),
        ...SCOPE_PARAMS.map((name) => params[name] ?? null),
    ])
}

export function rememberMapView(fingerprint, { center, zoom }) {
    const views = rememberedMapViews()

    views.delete(fingerprint)
    views.set(fingerprint, { center, zoom })
    if (views.size > MAX_REMEMBERED_VIEWS) {
        views.delete(views.keys().next().value)
    }

    clearTimeout(storeTimer)
    storeTimer = setTimeout(storeMapViews, STORE_DELAY_MS)
}

window.addEventListener("pagehide", () => {
    if (storeTimer !== null) {
        storeMapViews()
    }
})

function storeMapViews() {
    clearTimeout(storeTimer)
    storeTimer = null

    try {
        sessionStorage.setItem(
            Const.sessionStore.mapViews,
            JSON.stringify(Object.fromEntries(rememberedMapViews())),
        )
    } catch (error) {
        console.warn("Could not store the map views", error)
    }
}

export function rememberedMapView(fingerprint) {
    return rememberedMapViews().get(fingerprint) ?? null
}

export function setDisplayedMapView(view) {
    displayedView = view
}

export function getDisplayedMapView() {
    return displayedView
}

function rememberedMapViews() {
    if (rememberedViews) {
        return rememberedViews
    }

    rememberedViews = new Map()

    try {
        const saved = JSON.parse(
            sessionStorage.getItem(Const.sessionStore.mapViews) || "{}",
        )
        Object.entries(saved)
            .filter(([, view]) => isMapView(view))
            .forEach(([fingerprint, view]) =>
                rememberedViews.set(fingerprint, view),
            )
    } catch (error) {
        console.warn("Could not read the remembered map views", error)
    }

    return rememberedViews
}

function isMapView(view) {
    return (
        Array.isArray(view?.center) &&
        view.center.length === 2 &&
        view.center.every(Number.isFinite) &&
        Number.isFinite(view.zoom)
    )
}
