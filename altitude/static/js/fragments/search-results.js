import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { setViewedAlbum } from "../common/album-list.js"
import { showFieldsOfResults } from "../common/field-list.js"
import { recountIfEmpty } from "../common/folder-tree.js"
import { setViewedLocation } from "../common/location-list.js"
import { setViewedFolderScope } from "../common/viewed-folder-scope.js"
import { isInMapPanel, setMapPanelCount } from "../map/map-panel.js"
import { disposeMapView } from "../map/map-view.js"
import { bindBoxSelection, commitBox } from "../search-results/box-selection.js"
import { bindFilteredTitle } from "../search-results/filtered-title.js"
import { bindInfiniteScroll } from "../search-results/infinite-scroll.js"
import { bindLazyImages } from "../search-results/lazy-images.js"
import { bindMetadataVisibility } from "../search-results/metadata-visibility.js"
import { bindPageWindow } from "../search-results/page-window.js"
import { bindStickyOffsets } from "../search-results/sticky-offsets.js"
import { bindAssetSelection } from "../search-results/selection.js"
import { ensureViewSettingsControl } from "../search-results/view-settings-control.js"
import { bindVisibleThumbnails } from "../search-results/visible-thumbnails.js"

export function hydrateSearchResultsFragment({ fragmentEl }) {
    const contentElement = document.getElementById("content")
    const assetsElement = fragmentEl.querySelector("#assets")
    const total = Number(fragmentEl.dataset.resultsTotal || 0)
    const isTotalCapped = fragmentEl.dataset.resultsTotalCapped === "true"
    const scrollElement = isInMapPanel(fragmentEl)
        ? document.getElementById("mapPanelContent")
        : contentElement

    Alpine.store(Const.state.selectedAssets).reset()
    scrollElement?.scrollTo({ top: 0, behavior: "auto" })

    if (isInMapPanel(fragmentEl)) {
        setMapPanelCount(total, isTotalCapped)
    } else {
        disposeMapView()

        Alpine.store(Const.state.resultsTotal).set(total, isTotalCapped)
        Alpine.store(Const.state.searchParams).resultsLanded(
            fragmentEl.dataset.resultsRequest,
        )
        syncViewedScope(fragmentEl)
        showFieldsOfResults()
        if (total > 0) {
            recountIfEmpty(
                fragmentEl.dataset.resultsRepoId,
                fragmentEl.dataset.resultsFolderId,
            )
        }
        ensureViewSettingsControl(fragmentEl)
        bindStickyOffsets({ fragmentEl })
        bindFilteredTitle({ fragmentEl })

        if (fragmentEl.dataset.resultsView === Const.views.triage) {
            Alpine.store(Const.state.sequencesToCurate).refresh()
        }

        bindBoxSelection({
            areaElement: assetsElement,
            scrollElement: contentElement,
            itemSelector: `#assets div[${Const.attributes.assetId}]`,
            onBox: (thumbnailEls, mode) =>
                commitBox(
                    thumbnailEls.map((el) => el.dataset.assetId),
                    mode,
                ),
        })
        bindVisibleThumbnails({ fragmentEl, assetsElement, contentElement })
    }

    if (!assetsElement) {
        return
    }

    bindAssetSelection({ assetsElement })
    bindInfiniteScroll({ assetsElement })
    bindPageWindow({
        assetsElement,
        scrollElement,
        rowAbove: fragmentEl.querySelector("#duplicatesRow"),
    })
    bindLazyImages({ assetsElement })
    bindMetadataVisibility({ assetsElement })
}

function syncViewedScope(fragmentEl) {
    const {
        resultsRepoId,
        resultsView,
        resultsFolderId,
        resultsAlbumId,
        resultsLocationId,
    } = fragmentEl.dataset
    const hasScope =
        resultsView !== Const.views.triage &&
        resultsView !== Const.views.trashbin

    setViewedFolderScope({
        repoId: resultsRepoId,
        folderId: hasScope ? resultsFolderId : null,
    })
    setViewedAlbum(hasScope ? resultsAlbumId : null)
    setViewedLocation(hasScope ? resultsLocationId : null)
}
