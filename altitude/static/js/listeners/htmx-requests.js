import {
    getRequestSource,
    getResponseRetarget,
    getResponseStatus,
    isRequestSuccessful,
} from "../common/htmx-events.js"
import { reportRequestFailure } from "../common/request-failure.js"
import { selectTab } from "../common/navigation.js"
import { isDialogOperationRequest } from "../fragments/dialog-operations.js"
import { readSuccessEvent } from "../fragments/helpers.js"
import { isModalOpenRequest } from "../common/modal.js"
import { goToLogin, isUnauthorized } from "../common/session.js"
import { searchWithoutWhatIsGone } from "../search-results/not-found.js"

export function registerHtmxRequestListeners(app) {
    document.body.addEventListener("htmx:after:request", (event) => {
        if (isUnauthorized(getResponseStatus(event))) {
            goToLogin()
            return
        }

        if (isModalOpenRequest(event) || isDialogOperationRequest(event)) {
            return
        }

        const sourceEl = getRequestSource(event)

        if (!isRequestSuccessful(event)) {
            if (searchWithoutWhatIsGone(event)) {
                return
            }
            if (!sourceEl?.hasAttribute?.("data-app-silent-failure")) {
                reportRequestFailure(event)
            }
            return
        }

        if (getResponseRetarget(event)) {
            return
        }

        if (sourceEl?.matches?.('[role="tab"]')) {
            selectTab(sourceEl)
        }

        const successEvent = readSuccessEvent(sourceEl, sourceEl)
        if (successEvent) {
            app.dispatch(successEvent.name, successEvent.detail)
        }
    })

    document.body.addEventListener("htmx:after:settle", (event) => {
        event.detail.newContent.forEach((node) => {
            if (node instanceof Element) {
                app.hydrateFragments(node)
            }
        })
    })
}
