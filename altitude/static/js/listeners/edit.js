import { Const } from "../constants.js"
import { showVersionInGrid } from "../search-results/cell-version.js"

export function registerEditListeners(app) {
    const on = (event, handler) =>
        document.body.addEventListener(Const.events[event], handler)

    on("showOriginalHeld", (event) => {
        app.showOriginal.holdKey(event.detail.held)
    })
    on("toggleEditPanel", () => app.editPanel.toggle({ fromKey: true }))
    on("toggleCropTool", () => app.editPanel.toggleCropTool())
    on("cycleCropGuide", () => app.editPanel.cycleCropGuide())
    on("editDone", () => app.editPanel.done())
    on("undoEdit", () => app.editPanel.undo())
    on("redoEdit", () => app.editPanel.redo())
    on("latestVersionChanged", ({ detail: { assetId, latest, leaves } }) => {
        showVersionInGrid({
            repoId: app.context.getRepoId(),
            assetId,
            latest,
        })
        app.searchDetailCoordinator.showLatestVersion({
            assetId,
            latest,
            leaves,
        })
        app.dispatch(Const.events.peopleChanged)
    })
}
