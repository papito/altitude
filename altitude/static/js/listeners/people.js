import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { closeModal } from "../common/modal.js"
import { reportFailure } from "../common/request-failure.js"
import { showSuccessSnackBar, showWarningSnackBar } from "../common/snackbar.js"
import { searchAgainForPersonChip } from "../search-results/filtered-title.js"
import { reloadPersonTitle } from "../search-results/person-title.js"
import { runSearch } from "../search-results/search.js"

export function registerPeopleListeners(app) {
    document.body.addEventListener(Const.events.confirmPersonMerge, (event) => {
        const mergeSourceId = event.detail.mergeSourceId
        const mergeDestId = event.detail.mergeDestId

        if (mergeSourceId === mergeDestId) {
            return
        }

        htmx.ajax(
            "GET",
            `/htmx/people/r/${app.context.getRepoId()}/modals/merge`,
            {
                swap: "innerHTML",
                target: "#modalContent",
                values: { ...event.detail },
                onFailure: (failure) =>
                    settleMergeFailure(app, failure, closeModal),
            },
        )
    })

    document.body.addEventListener(Const.events.personMergeFailed, (event) => {
        settleMergeFailure(app, event.detail.failure, event.detail.close)
    })

    document.body.addEventListener(Const.events.personMerged, (event) => {
        const { mergeSourceId, mergeDestId } = event.detail

        app.dispatch(Const.events.peopleChanged, { personId: mergeSourceId })

        showSuccessSnackBar("People merged")

        const searchParams = Alpine.store(Const.state.searchParams)

        if (searchParams.names("personId", mergeSourceId)) {
            searchParams.replaceId("personId", mergeSourceId, mergeDestId)
            runSearch()
        } else if (searchParams.names("personId", mergeDestId)) {
            runSearch()
        }
    })

    document.body.addEventListener(Const.events.personNameEdited, (event) => {
        const { personId } = event.detail

        app.dispatch(Const.events.peopleChanged, { personId })
        reloadPersonTitle(app.context.getRepoId(), personId)
        searchAgainForPersonChip(personId)
    })

    document.body.addEventListener(Const.events.personCoverFaceSet, (event) => {
        const src = `/content/r/${app.context.getRepoId()}/face/${event.detail.faceId}`

        personCellElements(event.detail.personId, ".image img").forEach(
            (imageEl) => {
                imageEl.src = src
            },
        )
    })

    document.body.addEventListener(
        Const.events.personMarkedAsBadMatch,
        (event) => {
            app.dispatch(Const.events.peopleChanged, {
                personId: event.detail.personId,
            })
        },
    )
}

function settleMergeFailure(app, failure, close) {
    if (failure.status === 404) {
        showWarningSnackBar(
            "One of these people is no longer available to merge",
        )
        app.dispatch(Const.events.peopleChanged)
        close?.()
        return
    }

    reportFailure(failure, "The merge failed")
}

function personCellElements(personId, selector) {
    return document.querySelectorAll(
        `#people [data-person-id="${personId}"] ${selector}`,
    )
}
