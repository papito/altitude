import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { closeModal } from "../common/modal.js"
import { reportFailure } from "../common/request-failure.js"
import { showSuccessSnackBar, showWarningSnackBar } from "../common/snackbar.js"
import { searchAgainForPersonChip } from "../search-results/filtered-title.js"
import { reloadPersonTitle } from "../search-results/person-title.js"
import { runSearch } from "../search-results/search.js"

/**
 * A person's cell may be in both of the People tab's panes, so a cover face change patches every cell
 * of the person. A merge, a discard or a rename can move people between buckets (a rename makes an
 * Unmatched person Matched), so those announce `peopleChanged` and the panes reload instead.
 */
export function registerPeopleListeners(app) {
    // The whole detail goes out as the modal's request values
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
                // Closes the dialog that offered the merge, such as Rename's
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

        // A merge runs no search of its own; only results naming one of the two are stale. The source
        // is gone, so the destination takes its place in the search
        const searchParams = Alpine.store(Const.state.searchParams)

        if (searchParams.names("personId", mergeSourceId)) {
            searchParams.replaceId("personId", mergeSourceId, mergeDestId)
            runSearch()
        } else if (searchParams.names("personId", mergeDestId)) {
            runSearch()
        }
    })

    /**
     * The People tab reloads rather than patching the cell, since a rename can move the person from
     * Unmatched to Matched. A results title showing the person is read again; a filtered search's
     * person chip comes from the search, which runs again.
     */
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

/**
 * Every stale merge, at the modal's open or its submit, is a 404 whose text is internal. Either person
 * may be the one gone, so every pane reloads.
 */
function settleMergeFailure(app, failure, close) {
    if (failure.status === 404) {
        showWarningSnackBar(
            "One of the two people was merged or removed meanwhile",
        )
        app.dispatch(Const.events.peopleChanged)
        close?.()
        return
    }

    reportFailure(failure, "Could not merge the people")
}

function personCellElements(personId, selector) {
    return document.querySelectorAll(
        `#people [data-person-id="${personId}"] ${selector}`,
    )
}
