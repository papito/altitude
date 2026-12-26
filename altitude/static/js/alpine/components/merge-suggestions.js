import { Const } from "../../constants.js"
import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { dropRepeat } from "../../common/held-key.js"
import {
    reportHttpFailure,
    reportUnaskedReadFailure,
} from "../../common/request-failure.js"
import {
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../../common/snackbar.js"
import { http, readPartial } from "../../http/client.js"
import { keepingGridViewport } from "../../search-results/page-window.js"

/**
 * The merge suggestions of the person whose results are shown, on their host between the results title and the toolbar. The
 * server renders them all (`htmx/merge_suggestions`), and this shows one. They are read again after a "Not the same person", its
 * Undo and any change to a person.
 */
export function mergeSuggestions() {
    // The host is saved in `init`: `$root` is found from the pressed button, which an answer removes
    let hostEl = null
    let listeners = null
    let lastRead = 0
    let isAnswering = false

    return {
        // Of the suggestion shown
        index: 0,

        init() {
            hostEl = this.$root
            listeners = new AbortController()
            const { signal } = listeners
            document.body.addEventListener(
                Const.events.peopleChanged,
                ({ detail }) => {
                    // A change to assets announces this too, with `countsOnly`: it changes no suggestion
                    if (!detail?.countsOnly) {
                        this.load()
                    }
                },
                { signal },
            )
            document.body.addEventListener(
                Const.events.personCoverFaceSet,
                () => this.load(),
                { signal },
            )
            hostEl.addEventListener(
                Const.events.mergeSuggestionBack,
                ({ detail }) => this.load(detail.personId),
                { signal },
            )
            this.load()
        },

        destroy() {
            listeners.abort()
        },

        /** Reads the suggestions again and shows the person's, or the one now in its place */
        async load(
            personId = this.suggestions()[this.index]?.dataset.personId,
        ) {
            const read = ++lastRead
            let panelEl = null
            let failure = null
            try {
                panelEl = await readPartial(hostEl.dataset.appSuggestionsUrl)
            } catch (error) {
                failure = error
            }
            if (read !== lastRead || !hostEl.isConnected) {
                return
            }
            // On a 404 the viewed person was merged into another, whose results the merge shows
            if (failure && failure.response?.status !== 404) {
                reportUnaskedReadFailure(failure)
                return
            }

            keepingScrolledGrid(() => {
                hostEl.replaceChildren(...(panelEl ? [panelEl] : []))
                const suggestions = this.suggestions()
                const place = suggestions.findIndex(
                    (el) => el.dataset.personId === personId,
                )
                this.show(
                    place < 0
                        ? Math.max(
                              0,
                              Math.min(this.index, suggestions.length - 1),
                          )
                        : place,
                )
            })
        },

        suggestions() {
            return [
                ...hostEl.querySelectorAll(`[${Const.attributes.personId}]`),
            ]
        },

        show(index) {
            this.index = index
            this.suggestions().forEach((el, i) => (el.hidden = i !== index))
        },

        previous() {
            this.turn(-1, "previous")
        },

        next() {
            this.turn(1, "next")
        },

        turn(step, control) {
            const { length } = this.suggestions()
            const byPointer = isLastPressByPointer()
            keepingScrolledGrid(() =>
                this.show((this.index + step + length) % length),
            )
            this.focusOn(control, byPointer)
        },

        /**
         * Keeps the two people as different and shows the next suggestion in the same place. The later clicks of a double
         * click are dropped, as they would answer the next one, and so is a press while an answer is out.
         */
        async keepDifferent(event) {
            if (event.detail > 1 || isAnswering) {
                return
            }

            const { personId, personName, appDistinctUrl } =
                this.suggestions()[this.index].dataset
            const byPointer = isLastPressByPointer()

            isAnswering = true
            try {
                await http.put(appDistinctUrl)
                showSuccessSnackBar(
                    `${personName} won’t be suggested here again`,
                    {
                        label: "Undo",
                        isUndo: true,
                        run: () =>
                            undo({
                                appDistinctUrl,
                                hostId: hostEl.id,
                                personId,
                            }),
                    },
                )
            } catch (error) {
                reportAnswerFailure(error)
            }
            try {
                if (hostEl.isConnected) {
                    await this.load()
                }
            } finally {
                isAnswering = false
            }
            this.focusOn("different", byPointer)
        },

        /** Focuses that control of the shown suggestion, else the results pane, unless focus has moved elsewhere */
        focusOn(control, byPointer) {
            const focusedEl = document.activeElement
            const hasMoved =
                focusedEl !== document.body && !hostEl.contains(focusedEl)
            if (hasMoved || !hostEl.isConnected) {
                return
            }

            const controlEl = this.suggestions()[this.index]?.querySelector(
                `[data-app-suggestion-control="${control}"]`,
            )
            focusBack(controlEl ?? focusableResultsPane(), byPointer, {
                preventScroll: true,
            })
        },

        dropRepeat,
    }
}

/** Shows the suggestion again where the page still has the viewed person's results */
async function undo({ appDistinctUrl, hostId, personId }) {
    try {
        await http.delete(appDistinctUrl)
    } catch (error) {
        reportHttpFailure(error)
        return
    }
    document.getElementById(hostId)?.dispatchEvent(
        new CustomEvent(Const.events.mergeSuggestionBack, {
            detail: { personId },
        }),
    )
}

/** On a 404 either person was merged away or deleted */
function reportAnswerFailure(error) {
    if (error?.response?.status === 404) {
        showWarningSnackBar("One of these people is no longer available")
    } else {
        reportHttpFailure(error)
    }
}

/** Runs a change of the panel's height. In a scrolled pane the photos on screen stay where they are */
function keepingScrolledGrid(change) {
    if (document.getElementById("content").scrollTop > 0) {
        keepingGridViewport(document.getElementById("assets"), change)
    } else {
        change()
    }
}

// Focusable only this once, or every click between the photos would focus the pane
function focusableResultsPane() {
    const contentEl = document.getElementById("content")
    contentEl.tabIndex = -1
    contentEl.addEventListener(
        "blur",
        () => contentEl.removeAttribute("tabindex"),
        { once: true },
    )
    return contentEl
}
