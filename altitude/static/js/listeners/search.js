import { Const } from "../constants.js"

export function registerSearchListeners(app) {
    document.body.addEventListener(Const.events.showNext, () => {
        app.searchDetailCoordinator.handleShowNext()
    })

    document.body.addEventListener(Const.events.showPrevious, () => {
        app.searchDetailCoordinator.handleShowPrevious()
    })

    document.body.addEventListener(Const.events.showNextInStack, () => {
        app.searchDetailCoordinator.stepInStack({ forward: true })
    })

    document.body.addEventListener(Const.events.showPreviousInStack, () => {
        app.searchDetailCoordinator.stepInStack({ forward: false })
    })

    document.body.addEventListener(Const.events.togglePlayback, () => {
        app.searchDetailCoordinator.togglePlayback()
    })

    document.body.addEventListener(Const.events.toggleDetailPanel, () => {
        app.detailPanel.toggle()
    })

    document.body.addEventListener(Const.events.toggleFaceHighlights, () => {
        if (app.context.hasFeature(Const.features.people)) {
            app.detailPanel.toggleHighlights({ fromKey: true })
        }
    })

    document.body.addEventListener(Const.events.showDetailMember, (event) => {
        app.searchDetailCoordinator.showMember(event.detail.assetId)
    })

    document.body.addEventListener(Const.events.showVersion, (event) => {
        app.searchDetailCoordinator.showVersion(event.detail)
    })

    document.body.addEventListener(Const.events.toggleFullscreen, () => {
        app.detailFullscreen.toggle()
    })
}
