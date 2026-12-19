import { reportFailure } from "../../common/request-failure.js"
import { announcePolitely } from "../../common/snackbar.js"
import { http } from "../../http/client.js"

/**
 * The History dialog (`htmx/external_history_dialog`), from its root: its filters at the top, its list of the External folder
 * history (`htmx/external_history`), and the files of an entry (`htmx/external_history_files`).
 *
 * The filters apply on change, with no button to press: the toggle of "All" and "<name> only" as a side is pressed, where an
 * External folder opened the dialog (opened from the root folder's ⋯ menu it has "All" alone, and no toggle), each Changes chip
 * as it is turned on or off, and the Dates as their calendar closes on a range or the field is cleared (`date-range-set`).
 * Each change reads the first page anew by what the top holds (`stateOf`) and puts it in the list's place: an entry that was open
 * closes, what the dialog opened with over the list (a refusal, what came of a Restore, which its entry says too) goes, the
 * entries scroll to their top, and how many are shown is said politely, never how many match. The control that changed keeps the
 * focus. A read still out is aborted for the newest, so the list is always of the last change. The last chip on is disabled, as a
 * read names one kind or more.
 *
 * "Show more" adds the next page, read from the cursor that its URL carries with the filter of the list, so all that it brings is
 * older than what is shown. An entry's files are read as it opens, and a page at a time after that.
 *
 * Its reads go by axios: an htmx request from inside a dialog is a dialog operation, whose success closes the dialog. "Show more"
 * and the files are each read one request at a time (`aria-busy`), and a press meanwhile asks nothing; what comes for a list that
 * a change of the filters took away is dropped. A failed read is reported as a failed htmx request is (`reportFailure`), one that
 * got no answer too, as a press asked for each, and is asked again by the next press, opening or change. One of the filters leaves
 * the list as it was, and puts the top back as the list has it (`putBack`), so that the top never shows a filter that the list is
 * not of once no read is out. An aborted read says nothing: a newer one is out, or the dialog closed.
 *
 * A confirmation opens in the place of the dialog, as each of the dialog's actions does, with the filter that the shown list was
 * read by, which the list carries (`data-app-history-state`: the External folder if any, "All" or not, the kinds and the days),
 * so that the dialog that comes back after it shows the history as it was. It differs from what the top holds only while a read
 * is out.
 */
export function externalHistory() {
    // The read of the filters still out. Closure state rather than component data, as nothing shows it
    let reading = null

    return {
        init() {
            // An entry rendered open, as the dialog comes back after Purge now, has its files read at once
            this.$root
                .querySelectorAll("details[open][data-app-files-url]")
                .forEach((entry) => this.readFiles(entry))
        },

        destroy() {
            reading?.abort()
        },

        /** A side of the toggle pressed: the other is released, and the list read anew. The pressed side does nothing */
        pickScope(event) {
            const side = event.target.closest("[data-app-history-all]")
            if (!side || side.getAttribute("aria-pressed") === "true") {
                return
            }
            pressScope(event.currentTarget, side.dataset.appHistoryAll)
            this.applyFilters()
        },

        /** A chip turned on or off: the last one on is disabled, and the list read anew */
        pickChanges(event) {
            disableLastOn(event.currentTarget)
            this.applyFilters()
        },

        /**
         * The first page by what the top holds, in the list's place, aborting a read of the filters still out. Where it fails, the
         * list stays and the top is put back as the list has it
         */
        async applyFilters() {
            const filters = this.$root.querySelector(
                "[data-app-history-filters]",
            )
            const url = `${filters.dataset.appHistoryUrl}?${stateOf(filters)}`
            reading?.abort()
            const asked = new AbortController()
            reading = asked
            let answer
            try {
                answer = await answerOf(url, asked.signal)
            } catch (error) {
                if (!asked.signal.aborted) {
                    reportReadFailure(error, url)
                    putBack(
                        filters,
                        this.$root.querySelector("[data-app-history-state]"),
                    )
                }
                return
            } finally {
                if (reading === asked) {
                    reading = null
                }
            }

            this.$root
                .querySelectorAll("[data-app-refusal], #externalRestored")
                .forEach((said) => said.remove())
            this.$root
                .querySelector("[data-app-history-state]")
                .replaceWith(answer)
            this.$root.querySelector("[data-app-history-scroller]").scrollTop =
                0
            const shown = answer.querySelectorAll(
                "[data-app-history-entry]",
            ).length
            announcePolitely(
                shown === 0
                    ? "No entries match"
                    : shown === 1
                      ? "1 entry"
                      : `${shown} entries`,
            )
        },

        /** The entries of the next page, after those shown, and "Show more" again for the page after it, if any */
        async showMore(button) {
            const list = button
                .closest("[data-app-history-state]")
                .querySelector("[data-app-history-entries]")
            const answer = await this.read(
                button,
                button.dataset.appMoreEntries,
            )
            if (!answer) {
                return
            }
            const added = [
                ...answer.querySelectorAll("[data-app-history-entry]"),
            ]
            list.append(...added)
            this.follow(button, list, added, {
                next: answer.querySelector("[data-app-more-entries]"),
                url: "appMoreEntries",
                said:
                    added.length === 1
                        ? "1 more entry"
                        : `${added.length} more entries`,
            })
        },

        /** The first page of an entry's files, as it opens: once, unless that read failed */
        async readFiles(entry) {
            if (!entry.open || entry.dataset.appRead) {
                return
            }
            const answer = await this.read(entry, entry.dataset.appFilesUrl)
            if (answer) {
                entry.dataset.appRead = "true"
                entry.querySelector("[data-app-files]").replaceChildren(answer)
            }
        },

        /** The next page of an entry's files, after those shown, and "Show more" again for the page after it, if any */
        async showMoreFiles(button) {
            const answer = await this.read(button, button.dataset.appMoreFiles)
            if (!answer) {
                return
            }
            const list = button
                .closest("[data-app-history-files]")
                .querySelector("[data-app-file-list]")
            const added = [
                ...answer.querySelector("[data-app-file-list]").children,
            ]
            list.append(...added)
            this.follow(button, list, added, {
                next: answer.querySelector("[data-app-more-files]"),
                url: "appMoreFiles",
                said:
                    added.length === 1
                        ? "1 more file"
                        : `${added.length} more files`,
            })
        },

        /**
         * Opens the confirmation that the control asks for of what it names, in the place of the dialog, with the filter that the
         * shown list was read by. In the URL, as htmx sends a value of several kinds as one
         */
        confirm(button) {
            const asked = new URLSearchParams(
                JSON.parse(button.dataset.appConfirm),
            )
            const state = button.closest("[data-app-history-state]").dataset
                .appHistoryState
            htmx.ajax(
                "GET",
                `${button.dataset.appConfirmUrl}?${asked}&${state}`,
                { target: "#modalContent", swap: "innerHTML" },
            )
        },

        /**
         * After a "Show more" added to the list: it asks for the page after that one where there is one, and keeps the focus,
         * which is told what came. Where there is none it goes, and the focus goes to the first that it added, or else the
         * list's last
         */
        follow(button, list, added, { next, url, said }) {
            if (next) {
                button.dataset[url] = next.dataset[url]
                announcePolitely(`${said} shown`)
                return
            }
            button.remove()
            ;(added[0] ?? list.lastElementChild)?.focus()
        },

        /**
         * The answer of a read for `source`, as an element, or none where the read failed, where one for it is out still, or
         * where `source` left the dialog meanwhile, as the list it was in was read anew
         */
        async read(source, url) {
            if (source.getAttribute("aria-busy") === "true") {
                return null
            }
            source.setAttribute("aria-busy", "true")
            try {
                const answer = await answerOf(url)
                return source.isConnected ? answer : null
            } catch (error) {
                reportReadFailure(error, url)
                return null
            } finally {
                source.removeAttribute("aria-busy")
            }
        },
    }
}

/**
 * The parameters of a read by what the top of the dialog holds: each of its named fields that is set (the External folder, "All",
 * the days), and each kind of each chip that is on, under the name the chips' group gives (`data-app-history-kinds-param`)
 */
function stateOf(filters) {
    const state = new URLSearchParams()
    filters.querySelectorAll("input[name]").forEach((field) => {
        if (field.value) {
            state.append(field.name, field.value)
        }
    })
    const changes = filters.querySelector("[data-app-history-kinds-param]")
    changes
        .querySelectorAll("[data-app-history-kinds]:checked")
        .forEach((chip) =>
            chip.dataset.appHistoryKinds
                .split(" ")
                .forEach((kind) =>
                    state.append(changes.dataset.appHistoryKindsParam, kind),
                ),
        )
    return state
}

/** The toggle's side of `all` (`data-app-history-all`: "true" for "All", empty for the External folder's) pressed, and in its field */
function pressScope(toggle, all) {
    toggle
        .querySelectorAll("[data-app-history-all]")
        .forEach((side) =>
            side.setAttribute(
                "aria-pressed",
                String(side.dataset.appHistoryAll === all),
            ),
        )
    toggle.querySelector("input[name]").value = all
}

/** Of the Changes chips (`data-app-history-kinds-param`), the last one on disabled, as a read names one kind or more */
function disableLastOn(changes) {
    const chips = [...changes.querySelectorAll("[data-app-history-kinds]")]
    const on = chips.filter((chip) => chip.checked)
    chips.forEach((chip) => {
        chip.disabled = on.length === 1 && chip.checked
    })
}

/**
 * The top put back as `list` has it (`data-app-history-state`, the parameters it was read by), as a read of the filters failed: the
 * toggle's side, where it has one, each chip on where the list keeps every kind of its group, as the dialog renders them, and the
 * Dates, which take their days as already settled, so that putting them back asks for no read (`date-range-put`). The External
 * folder's field never changes, nor does "All" where there is no toggle
 */
function putBack(filters, list) {
    const shown = new URLSearchParams(list.dataset.appHistoryState)
    const toggle = filters.querySelector("[data-app-history-scope]")
    if (toggle) {
        const all = toggle.querySelector("input[name]").name
        pressScope(toggle, shown.get(all) ?? "")
    }
    const changes = filters.querySelector("[data-app-history-kinds-param]")
    const kinds = new Set(shown.getAll(changes.dataset.appHistoryKindsParam))
    changes.querySelectorAll("[data-app-history-kinds]").forEach((chip) => {
        chip.checked = chip.dataset.appHistoryKinds
            .split(" ")
            .every((kind) => kinds.has(kind))
    })
    disableLastOn(changes)
    // Each component of the top, as the advanced search panel's Clear tells its fields: the Dates alone take it
    filters
        .querySelectorAll("[x-data]")
        .forEach((field) =>
            field.dispatchEvent(
                new CustomEvent("date-range-put", { detail: shown }),
            ),
        )
}

/**
 * The answer at `url`, as an element. The server writes a doctype before each partial, which a template's content leaves out
 */
async function answerOf(url, signal = undefined) {
    const response = await http.get(url, { responseType: "text", signal })
    const template = document.createElement("template")
    template.innerHTML = response.data
    return template.content.firstElementChild
}

/**
 * A read that failed, reported as a failed htmx request is. One that got no answer is reported too, though the TODO rows leave
 * theirs to the console: a press asked for each read of the dialog, and would otherwise seem to have done nothing
 */
function reportReadFailure(error, url) {
    if (!error?.response) {
        console.error(`Reading ${url} got no answer`, error)
    }
    const { status, headers, data } = error?.response ?? {}
    reportFailure({
        status,
        contentType: headers?.["content-type"],
        text: data,
        path: url,
    })
}
