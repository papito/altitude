import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { leaveSelection } from "../search-results/leave-selection.js"
import { runSearch } from "../search-results/search.js"
import { openMapPanel } from "./map-panel.js"
import { loadMapLibraries } from "../common/vendor-loader.js"
import { previewUrl } from "../common/content-urls.js"
import {
    currentScopeFingerprint,
    rememberedMapView,
    rememberMapView,
    setDisplayedMapView,
} from "./map-state.js"

const MAX_ZOOM = 19
const WORLD_VIEW = { center: [20, 0], zoom: 2 }
const FIT_MAX_ZOOM = 15
const FIT_PADDING_PX = 40
const CLUSTER_RADIUS_PX = 60
const CELLS_DEBOUNCE_MS = 150
const PIN_SIZE_PX = 56
const COORDINATE_DECIMALS = 6

let current = null

export async function hydrateMapViewFragment({ fragmentEl }) {
    try {
        await loadMapLibraries()
    } catch (error) {
        console.warn(
            "Leaflet or supercluster could not be loaded; there is no map",
            error,
        )
        return
    }

    if (!fragmentEl.isConnected) {
        return
    }

    disposeMapView()

    const repoId = window.ctx.getRepoId()
    const fingerprint = currentScopeFingerprint()

    const map = L.map(fragmentEl, { worldCopyJump: true, maxZoom: MAX_ZOOM })
    L.tileLayer(fragmentEl.dataset.mapTileUrl, {
        attribution: fragmentEl.dataset.mapAttribution,
        maxZoom: MAX_ZOOM,
    }).addTo(map)
    const pinsLayer = L.layerGroup().addTo(map)

    let cellsSequence = 0
    let cellsTimer = null

    function currentView() {
        const center = map.getCenter()
        return { center: [center.lat, center.lng], zoom: map.getZoom() }
    }

    async function requestCells() {
        const sequence = ++cellsSequence
        const zoom = Math.round(map.getZoom())
        const viewport = viewportOf(map)
        const query = Alpine.store(Const.state.searchParams).shownQueryString({
            viewport,
            zoom,
        })

        try {
            const response = await http.get(
                `/api/map/r/${repoId}/cells?${query}`,
            )
            if (sequence !== cellsSequence || current?.map !== map) {
                return
            }

            renderPins(response.data, { zoom, viewport })
        } catch (error) {
            if (sequence !== cellsSequence) {
                return
            }

            showErrorSnackBar(
                `Could not load the map: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    function scheduleCells() {
        clearTimeout(cellsTimer)
        cellsTimer = setTimeout(requestCells, CELLS_DEBOUNCE_MS)
    }

    function renderPins({ cells, locations }, { zoom, viewport }) {
        const index = new Supercluster({
            radius: CLUSTER_RADIUS_PX,
            // Leaflet's tile size: the default, 512, would halve the radius
            extent: 256,
            maxZoom: MAX_ZOOM,
            map: (props) => ({
                count: props.count,
                assetId: props.assetId,
                editRev: props.editRev,
                contentKey: props.contentKey,
                representedCount: props.count,
            }),
            reduce: (accumulated, props) => {
                accumulated.count += props.count
                if (props.representedCount > accumulated.representedCount) {
                    accumulated.assetId = props.assetId
                    accumulated.editRev = props.editRev
                    accumulated.contentKey = props.contentKey
                    accumulated.representedCount = props.representedCount
                }
            },
        })
        index.load(cells.map(cellFeature))

        const [south, west, north, east] = viewport.split(",").map(Number)
        const centerLng = map.getCenter().lng
        const cellDegrees = cellDegreesAt(zoom)

        pinsLayer.clearLayers()

        index
            .getClusters([west, south, east, north], zoom)
            .forEach((feature) => {
                const [lng, lat] = feature.geometry.coordinates
                const {
                    count,
                    assetId,
                    editRev,
                    contentKey,
                    cluster,
                    cluster_id: clusterId,
                } = feature.properties
                const point = [lat, nearestCopyOf(lng, centerLng)]

                if (count === 1) {
                    addAssetPin({ point, assetId, editRev, contentKey, count })
                    return
                }

                addAssetPin({
                    point,
                    assetId,
                    editRev,
                    contentKey,
                    count,
                    onClick: () => {
                        if (cluster) {
                            const expansionZoom =
                                index.getClusterExpansionZoom(clusterId)
                            if (expansionZoom <= MAX_ZOOM) {
                                map.flyTo(point, expansionZoom)
                                return
                            }

                            openMapPanel({
                                bbox: bboxOfCells(
                                    index.getLeaves(clusterId, Infinity),
                                    cellDegrees,
                                    centerLng,
                                ),
                            })
                            return
                        }

                        if (zoom < MAX_ZOOM) {
                            map.flyTo(point, Math.min(zoom + 2, MAX_ZOOM))
                            return
                        }

                        openMapPanel({
                            bbox: bboxOfCells(
                                [feature],
                                cellDegrees,
                                centerLng,
                            ),
                        })
                    },
                })
            })

        locations.forEach((location) => {
            addLocationPin({
                point: [
                    location.latitude,
                    nearestCopyOf(location.longitude, centerLng),
                ],
                location,
            })
        })
    }

    function addAssetPin({
        point,
        assetId,
        editRev,
        contentKey,
        count,
        onClick,
    }) {
        const iconEl = document.createElement("div")
        const imgEl = document.createElement("img")
        imgEl.src = previewUrl(repoId, assetId, editRev, contentKey)
        imgEl.alt = ""
        imgEl.draggable = false
        iconEl.append(imgEl)

        if (count > 1) {
            const badgeEl = document.createElement("div")
            badgeEl.className = "drag-count-badge"
            badgeEl.textContent = String(count)
            iconEl.append(badgeEl)
        } else {
            imgEl.setAttribute(
                "hx-get",
                `/htmx/asset/r/${repoId}/modals/asset-detail/${assetId}`,
            )
            imgEl.setAttribute("hx-target", "#imageDetailModalContent")
            imgEl.setAttribute("hx-trigger", "click")
        }

        const marker = L.marker(point, {
            icon: L.divIcon({
                className: "asset-pin",
                html: iconEl,
                iconSize: [PIN_SIZE_PX, PIN_SIZE_PX],
                iconAnchor: [PIN_SIZE_PX / 2, PIN_SIZE_PX / 2],
            }),
            title: count > 1 ? `${count} items` : "",
        }).addTo(pinsLayer)

        if (onClick) {
            marker.on("click", onClick)
        } else {
            htmx.process(marker.getElement())
        }
    }

    function addLocationPin({ point, location }) {
        const iconEl = document.createElement("div")
        const glyphEl = document.createElement("i")
        glyphEl.className = "fas fa-map-marker-alt"
        glyphEl.setAttribute("aria-hidden", "true")
        const pathEl = document.createElement("span")
        pathEl.className = "path"

        if (location.categoryName) {
            const categoryEl = document.createElement("span")
            categoryEl.className = "category"
            categoryEl.textContent = location.categoryName + Const.pathSeparator
            pathEl.append(categoryEl)
        }
        pathEl.append(location.name)
        iconEl.append(glyphEl, pathEl)

        L.marker(point, {
            icon: L.divIcon({
                className: "location-pin on-map",
                html: iconEl,
                iconSize: [28, 28],
                iconAnchor: [14, 28],
            }),
            title: `${location.count} ${location.count === 1 ? "item" : "items"}`,
        })
            .addTo(pinsLayer)
            .on("click", () => {
                leaveSelection(() =>
                    runSearch({ params: { locationId: location.id } }),
                )
            })
    }

    const remembered = rememberedMapView(fingerprint)
    const bounds = parseBounds(fragmentEl.dataset.mapBounds)

    if (remembered) {
        map.setView(remembered.center, remembered.zoom)
    } else if (bounds) {
        map.fitBounds(bounds, {
            padding: [FIT_PADDING_PX, FIT_PADDING_PX],
            maxZoom: FIT_MAX_ZOOM,
        })
    } else {
        map.setView(WORLD_VIEW.center, WORLD_VIEW.zoom)
    }

    map.on("moveend", () => {
        const view = currentView()
        rememberMapView(fingerprint, view)
        setDisplayedMapView(view)
        scheduleCells()
    })

    const resizeObserver = new ResizeObserver(() => map.invalidateSize())
    resizeObserver.observe(fragmentEl)

    current = {
        map,
        resizeObserver,
        cancelCells: () => clearTimeout(cellsTimer),
    }
    setDisplayedMapView(currentView())
    scheduleCells()

    const bbox = fragmentEl.closest('[data-app-fragment="search-results"]')
        ?.dataset.resultsBbox
    if (bbox) {
        openMapPanel({ bbox })
    }
}

export function disposeMapView() {
    if (!current) {
        return
    }

    const previous = current
    current = null
    previous.cancelCells()
    previous.resizeObserver.disconnect()
    setDisplayedMapView(null)

    try {
        previous.map.remove()
    } catch (error) {
        console.warn("Could not dispose of the previous map", error)
    }
}

function cellFeature(cell) {
    return {
        type: "Feature",
        geometry: {
            type: "Point",
            coordinates: [cell.longitude, cell.latitude],
        },
        properties: {
            count: cell.count,
            assetId: cell.assetId,
            editRev: cell.editRev,
            contentKey: cell.contentKey,
        },
    }
}

function parseBounds(value) {
    if (!value) {
        return null
    }

    const [south, west, north, east] = value.split(",").map(Number)

    return [
        [south, west],
        [north, east],
    ]
}

function viewportOf(map) {
    const bounds = map.getBounds()
    const south = Math.max(-90, bounds.getSouth())
    const north = Math.min(90, bounds.getNorth())
    let west = bounds.getWest()
    let east = bounds.getEast()

    if (east - west >= 360) {
        west = -180
        east = 180
    } else {
        west = wrapLongitude(west)
        east = wrapLongitude(east)
    }

    return [south, west, north, east]
        .map((value) => value.toFixed(COORDINATE_DECIMALS))
        .join(",")
}

function wrapLongitude(longitude) {
    return L.Util.wrapNum(longitude, [-180, 180], true)
}

function cellDegreesAt(zoom) {
    return 360 / 2 ** Math.max(0, Math.min(20, zoom)) / 4
}

// Leaflet draws a marker in one copy of the world only, so a view across the
// antimeridian would miss the pins on its other side
function nearestCopyOf(longitude, centerLongitude) {
    let nearest = longitude

    while (nearest - centerLongitude > 180) {
        nearest -= 360
    }
    while (nearest - centerLongitude < -180) {
        nearest += 360
    }

    return nearest
}

function bboxOfCells(cells, cellDegrees, centerLongitude) {
    let south = Infinity
    let north = -Infinity
    let west = Infinity
    let east = -Infinity

    cells.forEach((feature) => {
        const [lng, lat] = feature.geometry.coordinates
        const latIndex = Math.floor(lat / cellDegrees)
        const lngIndex = Math.floor(
            nearestCopyOf(lng, centerLongitude) / cellDegrees,
        )

        south = Math.min(south, latIndex * cellDegrees)
        north = Math.max(north, (latIndex + 1) * cellDegrees)
        west = Math.min(west, lngIndex * cellDegrees)
        east = Math.max(east, (lngIndex + 1) * cellDegrees)
    })

    if (east - west >= 360) {
        west = -180
        east = 180
    } else {
        west = wrapLongitude(west)
        east = wrapLongitude(east)
    }

    return [Math.max(-90, south), west, Math.min(90, north), east]
        .map((value) => value.toFixed(COORDINATE_DECIMALS))
        .join(",")
}
