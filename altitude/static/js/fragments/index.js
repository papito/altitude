import { findFragmentRoots } from "./helpers.js"
import { hydrateCurationFragment } from "./curation.js"
import { hydrateModalFragment } from "./modal.js"
import { hydrateInlineDialogFragment } from "./inline-dialog.js"
import { hydrateLocationEditorFragment } from "./location-editor.js"
import { hydrateImageDetailFragment } from "./image-detail.js"
import { hydrateSearchResultsFragment } from "./search-results.js"
import { hydrateMapViewFragment } from "../map/map-view.js"
import {
    hydrateAlbumListFragment,
    hydrateFieldListFragment,
    hydrateFolderTreeFragment,
    hydrateLocationListFragment,
} from "./explorer.js"
import { bindDialogOpeners } from "./dialog-openers.js"
import { bindSearchTriggers } from "../search-results/search-triggers.js"
import { ensureChoiceMenus } from "../common/choice-menus.js"

export function hydrateAppFragments({ root, app }) {
    findFragmentRoots(root, "modal").forEach((fragmentEl) => {
        hydrateModalFragment({ fragmentEl })
    })

    findFragmentRoots(root, "curation").forEach(() => {
        hydrateCurationFragment()
    })

    findFragmentRoots(root, "location-editor").forEach((fragmentEl) => {
        hydrateLocationEditorFragment({ fragmentEl })
    })

    findFragmentRoots(root, "inline-dialog").forEach((fragmentEl) => {
        hydrateInlineDialogFragment({ fragmentEl })
    })

    findFragmentRoots(root, "image-detail").forEach((fragmentEl) => {
        hydrateImageDetailFragment({
            fragmentEl,
            coordinator: app.searchDetailCoordinator,
            detailPanel: app.detailPanel,
            detailFullscreen: app.detailFullscreen,
            editStage: app.editStage,
            editPanel: app.editPanel,
            detailVersions: app.detailVersions,
            showOriginal: app.showOriginal,
        })
    })

    findFragmentRoots(root, "search-results").forEach((fragmentEl) => {
        hydrateSearchResultsFragment({ fragmentEl })
    })

    findFragmentRoots(root, "map-view").forEach((fragmentEl) => {
        hydrateMapViewFragment({ fragmentEl })
    })

    findFragmentRoots(root, "folder-tree").forEach(() => {
        hydrateFolderTreeFragment({ context: app.context })
    })

    findFragmentRoots(root, "album-list").forEach(() => {
        hydrateAlbumListFragment({ context: app.context })
    })

    findFragmentRoots(root, "location-list").forEach(() => {
        hydrateLocationListFragment({ context: app.context })
    })

    findFragmentRoots(root, "field-list").forEach(() => {
        hydrateFieldListFragment()
    })

    bindDialogOpeners({ root, hydrate: (el) => app.hydrateFragments(el) })
    ensureChoiceMenus(root)
    bindSearchTriggers(root)
}
