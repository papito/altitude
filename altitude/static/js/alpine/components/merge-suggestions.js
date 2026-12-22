import { Const } from "../../constants.js"
import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { dropRepeat } from "../../common/held-key.js"
import { reportHttpFailure } from "../../common/request-failure.js"
import { showSuccessSnackBar } from "../../common/snackbar.js"
import { http, readPartial } from "../../http/client.js"
import { keepingGridViewport } from "../../search-results/page-window.js"

/**
 * The merge suggestions of the person whose results are shown, on their host between the results title and the toolbar. The
 * server renders them all (`htmx/merge_suggestions`), and this shows one. They are read again after a "Not the same person", its
 * Undo and any change to a person.
 */
export function mergeSuggestions() {
    // Closure state rather than component data: nothing reactive reads any. The host is kept from the start, as `$root` is the
    // pressed button's, which an answer takes off the page
    let hostEl = null
    let onPeopleChanged = null
    let lastRead = 0
    let isAnswering = false

    return {
        // The place of the one shown
        index: 0,

        init() {
            hostEl = this.$root
            onPeopleChanged = ({ detail }) => {
                // An asset mutation announces one as well, for its assets, given or not
                if (!detail || !("assetIds" in detail)) {
                    this.load()
                }
            }
            document.body.addEventListener(
                Const.events.peopleChanged,
                onPeopleChanged,
            )
            this.load()
        },

        destroy() {
            document.body.removeEventListener(
                Const.events.peopleChanged,
                onPeopleChanged,
            )
        },

        /** Reads the suggestions again and shows the person's, or with them gone the one now in the place shown */
        async load(
            personId = this.suggestions()[this.index]?.dataset.personId,
        ) {
            const read = ++lastRead
            let panelEl = null
            try {
                panelEl = await readPartial(hostEl.dataset.appSuggestionsUrl)
            } catch (error) {
                // The viewed person was merged into another: the merge shows the other's results
                if (error?.response?.status !== 404) {
                    reportHttpFailure(error)
                    return
                }
            }
            if (read !== lastRead || !hostEl.isConnected) {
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
                        run: () =>
                            undo({
                                appDistinctUrl,
                                hostId: hostEl.id,
                                personId,
                            }),
                    },
                )
            } catch (error) {
                reportHttpFailure(error)
            }
            try {
                await this.load()
            } finally {
                isAnswering = false
            }
            this.focusOn("different", byPointer)
        },

        /**
         * The control of the suggestion shown, in the place of the one just pressed, or with none left the results pane. A
         * focus that has gone elsewhere since stays there.
         */
        focusOn(control, byPointer) {
            const focusedEl = document.activeElement
            if (focusedEl !== document.body && !hostEl.contains(focusedEl)) {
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
    document
        .getElementById(hostId)
        ?.dispatchEvent(
            new CustomEvent("merge-suggestion-back", { detail: personId }),
        )
}

/** Runs a change of the panel's height. In a scrolled pane the photos on screen stay where they are */
function keepingScrolledGrid(change) {
    if (document.getElementById("content").scrollTop > 0) {
        keepingGridViewport(document.getElementById("assets"), change)
    } else {
        change()
    }
}

// Focusable for this focus alone: a pane that is one always takes it on every click between the photos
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
