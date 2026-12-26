import { reportHttpFailure } from "../../common/request-failure.js"
import { announcePolitely } from "../../common/snackbar.js"
import { readPartial } from "../../http/client.js"

export function externalHistory() {
    let reading = null

    return {
        init() {
            this.$root
                .querySelectorAll("details[open][data-app-files-url]")
                .forEach((entry) => this.readFiles(entry))
        },

        destroy() {
            reading?.abort()
        },

        pickScope(event) {
            const side = event.target.closest("[data-app-history-all]")
            if (!side || side.getAttribute("aria-pressed") === "true") {
                return
            }
            pressScope(event.currentTarget, side.dataset.appHistoryAll)
            this.applyFilters()
        },

        pickChanges(event) {
            disableLastOn(event.currentTarget)
            this.applyFilters()
        },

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
                answer = await readPartial(url, asked.signal)
            } catch (error) {
                if (!asked.signal.aborted) {
                    reportHttpFailure(error)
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

        confirm(button) {
            const asked = new URLSearchParams(
                JSON.parse(button.dataset.appConfirm),
            )
            const state = button.closest("[data-app-history-state]").dataset
                .appHistoryState
            // htmx's `values` would join a repeated parameter into one value
            htmx.ajax(
                "GET",
                `${button.dataset.appConfirmUrl}?${asked}&${state}`,
                { target: "#modalContent", swap: "innerHTML" },
            )
        },

        follow(button, list, added, { next, url, said }) {
            if (next) {
                button.dataset[url] = next.dataset[url]
                announcePolitely(`${said} shown`)
                return
            }
            button.remove()
            ;(added[0] ?? list.lastElementChild)?.focus()
        },

        async read(source, url) {
            if (source.getAttribute("aria-busy") === "true") {
                return null
            }
            source.setAttribute("aria-busy", "true")
            try {
                const answer = await readPartial(url)
                return source.isConnected ? answer : null
            } catch (error) {
                reportHttpFailure(error)
                return null
            } finally {
                source.removeAttribute("aria-busy")
            }
        },
    }
}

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

function disableLastOn(changes) {
    const chips = [...changes.querySelectorAll("[data-app-history-kinds]")]
    const on = chips.filter((chip) => chip.checked)
    chips.forEach((chip) => {
        chip.disabled = on.length === 1 && chip.checked
    })
}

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
    filters
        .querySelectorAll("[x-data]")
        .forEach((field) =>
            field.dispatchEvent(
                new CustomEvent("date-range-put", { detail: shown }),
            ),
        )
}
