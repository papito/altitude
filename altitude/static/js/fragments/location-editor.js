import { showErrorSnackBar } from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { getDisplayedMapView } from "../map/map-state.js"
import { loadLeaflet } from "../common/vendor-loader.js"

const PIN_ZOOM = 12
const WORLD_VIEW = { center: [20, 0], zoom: 2 }
const HIDDEN_DECIMALS = 6
const READOUT_DECIMALS = 4

let current = null

export function hydrateLocationEditorFragment({ fragmentEl }) {
    fragmentEl
        .querySelector("#locationGeocode")
        ?.addEventListener("keydown", (event) => {
            if (event.key === "Enter") {
                event.preventDefault()
                fragmentEl.querySelector("#locationGeocodeBtn").click()
            }
        })

    whenFirstShown(fragmentEl, () => startEditor(fragmentEl))
}

function whenFirstShown(el, callback) {
    const observer = new ResizeObserver(([{ contentRect }]) => {
        if (contentRect.width > 0) {
            observer.disconnect()
            callback()
        }
    })
    observer.observe(el)
}

async function startEditor(fragmentEl) {
    try {
        await loadLeaflet()
    } catch (error) {
        console.warn(
            "Leaflet could not be loaded; the location editor has no map",
            error,
        )
        return
    }

    if (!fragmentEl.isConnected) {
        return
    }

    disposeCurrentEditor()

    const mapEl = fragmentEl.querySelector("#locationEditorMap")
    const latitudeEl = fragmentEl.querySelector('input[name="latitude"]')
    const longitudeEl = fragmentEl.querySelector('input[name="longitude"]')
    const readoutEl = fragmentEl.querySelector("#locationPinReadout")
    const nameEl = fragmentEl
        .closest("form")
        ?.querySelector('input[name="name"]')

    const map = L.map(mapEl, { worldCopyJump: true })
    L.tileLayer(fragmentEl.dataset.mapTileUrl, {
        attribution: fragmentEl.dataset.mapAttribution,
        maxZoom: 19,
    }).addTo(map)

    const pinIcon = L.divIcon({
        className: "location-pin",
        html: '<i class="fas fa-map-marker-alt" aria-hidden="true"></i>',
        iconSize: [28, 28],
        iconAnchor: [14, 28],
    })
    let marker = null

    function setPin(latlng) {
        // Leaflet gives longitudes beyond ±180 past the antimeridian
        const point = latlng.wrap()

        if (marker) {
            marker.setLatLng(point)
        } else {
            marker = L.marker(point, { draggable: true, icon: pinIcon }).addTo(
                map,
            )
            marker.on("dragend", () => setPin(marker.getLatLng()))
        }

        latitudeEl.value = point.lat.toFixed(HIDDEN_DECIMALS)
        longitudeEl.value = point.lng.toFixed(HIDDEN_DECIMALS)
        readoutEl.textContent = `${point.lat.toFixed(READOUT_DECIMALS)}, ${point.lng.toFixed(READOUT_DECIMALS)}`
    }

    map.on("click", (event) => setPin(event.latlng))

    const initialPin = parsePin(latitudeEl.value, longitudeEl.value)
    const displayedView = getDisplayedMapView()
    if (initialPin) {
        map.setView(initialPin, PIN_ZOOM)
        setPin(L.latLng(initialPin))
    } else if (displayedView) {
        map.setView(displayedView.center, displayedView.zoom)
    } else {
        map.setView(WORLD_VIEW.center, WORLD_VIEW.zoom)
    }

    // Leaflet measures again only as the window resizes: a map hidden by then
    // would keep a size of zero once it shows
    const resizeObserver = new ResizeObserver(() => map.invalidateSize())
    resizeObserver.observe(mapEl)

    bindGeocoder(fragmentEl, { map, setPin, nameEl })

    current = { map, resizeObserver }
}

function disposeCurrentEditor() {
    if (!current) {
        return
    }

    const previous = current
    current = null
    previous.resizeObserver.disconnect()

    try {
        previous.map.remove()
    } catch (error) {
        console.warn(
            "Could not dispose of the previous location editor map",
            error,
        )
    }
}

function parsePin(latitude, longitude) {
    const lat = Number(latitude)
    const lng = Number(longitude)

    if (
        latitude === "" ||
        longitude === "" ||
        !Number.isFinite(lat) ||
        !Number.isFinite(lng)
    ) {
        return null
    }

    return [lat, lng]
}

function bindGeocoder(fragmentEl, { map, setPin, nameEl }) {
    const inputEl = fragmentEl.querySelector("#locationGeocode")
    if (!inputEl) {
        return
    }

    const buttonEl = fragmentEl.querySelector("#locationGeocodeBtn")
    const resultsEl = fragmentEl.querySelector("#locationGeocodeResults")
    let searchSeq = 0

    async function search() {
        const q = inputEl.value.trim()
        if (!q) {
            return
        }

        const seq = ++searchSeq

        try {
            const response = await http.get(
                `/api/map/r/${window.ctx.getRepoId()}/geocode`,
                { params: { q } },
            )
            if (seq !== searchSeq || !fragmentEl.isConnected) {
                return
            }

            renderResults(response.data)
        } catch (error) {
            if (seq !== searchSeq) {
                return
            }

            showErrorSnackBar(
                `Place search failed: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    function renderResults(results) {
        if (results.length === 0) {
            const noneEl = document.createElement("div")
            noneEl.textContent = "No places found"
            resultsEl.replaceChildren(noneEl)
            return
        }

        resultsEl.replaceChildren(
            ...results.map((result) => {
                const resultEl = document.createElement("button")
                resultEl.type = "button"
                resultEl.textContent = result.label
                resultEl.addEventListener("click", () => {
                    const point = L.latLng(result.latitude, result.longitude)
                    map.setView(point, PIN_ZOOM)
                    setPin(point)

                    if (nameEl && !nameEl.value.trim()) {
                        nameEl.value = result.label.split(",")[0].trim()
                    }

                    resultsEl.replaceChildren()
                })
                return resultEl
            }),
        )
    }

    buttonEl.addEventListener("click", search)
}
