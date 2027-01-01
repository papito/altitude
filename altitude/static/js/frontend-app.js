import { Alpine } from "./lib/alpine.esm.min.js"
import { Const } from "./constants.js"
import { refreshAlbumCounts } from "./common/album-list.js"
import { refreshLocationCounts } from "./common/location-list.js"
import { refreshFieldCounts } from "./common/field-list.js"
import { refreshFolderCounts } from "./common/folder-tree.js"
import { reloadNav } from "./common/navigation.js"
import { createAfterChange } from "./assets/after-change.js"
import { createAssetActions } from "./assets/asset-actions.js"
import { createUndoAction } from "./assets/undo.js"
import { bindAppDragDrop } from "./dragdrop/index.js"
import { hydrateAppFragments } from "./fragments/index.js"
import { openCurationInLocation } from "./listeners/curation.js"
import {
    reloadDuplicatesNotice,
    reloadTriageSummary,
} from "./listeners/triage.js"
import { registerAppEventListeners } from "./listeners/index.js"
import { removeAssetsFromGrid } from "./search-results/cell-removal.js"
import { reloadDateRows } from "./search-results/date-rows.js"
import { createDetailAlbums } from "./search-results/detail-albums.js"
import { createDetailDate } from "./search-results/detail-date.js"
import { createDetailDownload } from "./search-results/detail-download.js"
import { createDetailFullscreen } from "./search-results/detail-fullscreen.js"
import { createDetailLocation } from "./search-results/detail-location.js"
import { createDetailPanel } from "./search-results/detail-panel.js"
import { createDetailLeave } from "./search-results/detail-leave.js"
import { createSearchDetailCoordinator } from "./search-results/detail-navigator.js"
import { createDetailStack } from "./search-results/detail-stack.js"
import { createDetailUrl } from "./search-results/detail-url.js"
import { createShowOriginal } from "./search-results/show-original.js"
import { createDetailVersions } from "./search-results/detail-versions.js"
import { reloadLocationRows } from "./search-results/location-rows.js"
import { bindSearchInput } from "./search-results/search-input.js"
import { bindSearchPanel } from "./search-results/search-panel.js"
import { reloadTriageTodos } from "./search-results/todo-rows.js"
import { initializeFrontendStores } from "./stores/app-stores.js"
import { createEditPanel } from "./edit/edit-panel.js"
import { createEditStage } from "./edit/edit-stage.js"

export class FrontendApp {
    constructor({ context }) {
        this.context = context
        this.started = false
        const repoId = () => context.getRepoId()
        const { afterChange, afterResultsReplaced } = createAfterChange({
            removeFromGrid: removeAssetsFromGrid,
            reloads: {
                nav: () => reloadNav(repoId()),
                folders: () => refreshFolderCounts(repoId()),
                albums: () => refreshAlbumCounts(repoId()),
                locations: () => refreshLocationCounts(repoId()),
                fields: refreshFieldCounts,
                triage: reloadTriageSummary,
                duplicates: reloadDuplicatesNotice,
                sequences: () =>
                    Alpine.store(Const.state.sequencesToCurate).refresh(),
                people: () =>
                    this.dispatch(Const.events.peopleChanged, {
                        countsOnly: true,
                    }),
                todoRows: reloadTriageTodos,
                locationRows: reloadLocationRows,
                dateRows: reloadDateRows,
            },
        })
        this.afterChange = afterChange
        this.afterResultsReplaced = afterResultsReplaced
        this.undoAction = createUndoAction({ context, afterChange })
        this.assetActions = createAssetActions({
            context,
            afterChange,
            undoAction: this.undoAction,
        })
        this.detailUrl = createDetailUrl({ context })
        this.detailPanel = createDetailPanel({
            context,
            detailUrl: this.detailUrl,
            afterChange,
        })
        this.detailStack = createDetailStack({
            context,
            detailPanel: this.detailPanel,
            afterChange,
            undoAction: this.undoAction,
        })
        this.detailLocation = createDetailLocation({
            detailPanel: this.detailPanel,
            detailStack: this.detailStack,
            assetActions: this.assetActions,
            afterChange,
        })
        this.detailAlbums = createDetailAlbums({
            detailPanel: this.detailPanel,
            detailStack: this.detailStack,
            assetActions: this.assetActions,
            afterChange,
        })
        this.detailDate = createDetailDate({
            detailPanel: this.detailPanel,
            detailStack: this.detailStack,
            assetActions: this.assetActions,
            afterChange,
        })
        this.editStage = createEditStage({
            detailPanel: this.detailPanel,
        })
        this.showOriginal = createShowOriginal()
        this.editPanel = createEditPanel({
            context,
            detailUrl: this.detailUrl,
            editStage: this.editStage,
            detailPanel: this.detailPanel,
            showOriginal: this.showOriginal,
        })
        this.detailVersions = createDetailVersions({
            context,
            detailPanel: this.detailPanel,
            editPanel: this.editPanel,
        })
        this.detailLeave = createDetailLeave({
            panels: [this.detailPanel, this.editPanel],
        })
        this.searchDetailCoordinator = createSearchDetailCoordinator({
            context,
            detailPanel: this.detailPanel,
            detailStack: this.detailStack,
            editStage: this.editStage,
            editPanel: this.editPanel,
            detailVersions: this.detailVersions,
            showOriginal: this.showOriginal,
            detailLeave: this.detailLeave,
        })
        this.detailDownload = createDetailDownload({ context })
        this.detailFullscreen = createDetailFullscreen()
    }

    start() {
        if (this.started) {
            return this
        }

        this.started = true
        initializeFrontendStores()
        registerAppEventListeners(this)
        this.detailUrl.start()
        this.detailPanel.start()
        this.detailStack.start()
        this.detailLocation.start()
        this.detailAlbums.start()
        this.detailDate.start()
        this.detailDownload.start()
        this.detailFullscreen.start()
        this.editStage.start()
        this.showOriginal.start()
        this.editPanel.start()
        this.detailVersions.start()
        this.detailLeave.start()
        Alpine.start()
        bindAppDragDrop(this)
        bindSearchInput()
        bindSearchPanel()

        this.hydrateFragments(document)

        return this
    }

    openCurationInLocation() {
        openCurationInLocation(this)
    }

    hydrateFragments(root) {
        hydrateAppFragments({ root, app: this })
    }

    dispatch(eventName, detail = {}) {
        document.body.dispatchEvent(new CustomEvent(eventName, { detail }))
    }
}
