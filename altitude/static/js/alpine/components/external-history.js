import { reportFailure } from "../../common/request-failure.js"
import { announcePolitely } from "../../common/snackbar.js"
import { http } from "../../http/client.js"

/**
 * An External folder history (`htmx/external_history`), in the dialog of an External folder or in the History dialog: "Show
 * more" of its entries, the files of an entry as it opens and a page at a time after that (`htmx/external_history_files`), and the
 * confirmations of Purge now of what they keep recoverable and of a deleted External folder's Restore.
 *
 * Its reads go by axios: an htmx request from inside a dialog is a dialog operation, whose success closes the dialog. What a read
 * brings is added to what is shown, never put in its place, so an entry that is open, and the pages of its files that were read,
 * stay as they are. "Show more" adds the entries after the last one shown: one written since the dialog opened is not added, as
 * the rest of the dialog shows what was so as it opened. Each part is read one request at a time (`aria-busy`), and a press
 * meanwhile asks nothing. A failed read is reported as a failed htmx request is (`reportFailure`), and is asked again by the
 * next press or opening.
 *
 * A confirmation opens in the place of the dialog, as each of the dialog's actions does, with what the History dialog shows, as
 * the list carries it in the parameters that "Show more" sends too (`data-app-history-state`), so that the dialog that comes
 * back after it shows the history as it was.
 */
export function externalHistory() {
    return {
        init() {
            // An entry rendered open, as the dialog comes back after Purge now, has its files read at once
            this.$root
                .querySelectorAll("details[open][data-app-files-url]")
                .forEach((entry) => this.readFiles(entry))
        },

        /** The entries after the last one shown, and "Show more" again for those after them, if any */
        async showMore(button) {
            const answer = await this.read(
                button,
                button.dataset.appMoreEntries,
            )
            if (!answer) {
                return
            }
            const list = this.$refs.entries
            const idOf = (entry) => entry.dataset.appHistoryEntry
            const shown = new Set([...list.children].map(idOf))
            const read = [
                ...answer.querySelectorAll("[data-app-history-entry]"),
            ]
            const last = list.lastElementChild && idOf(list.lastElementChild)
            const added = read
                .slice(read.findIndex((entry) => idOf(entry) === last) + 1)
                .filter((entry) => !shown.has(idOf(entry)))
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
         * Opens the confirmation that the control asks for of what it names, in the place of the dialog, with what the dialog
         * shows. In the URL, as htmx sends a value of several kinds as one
         */
        confirm(button) {
            const asked = new URLSearchParams(
                JSON.parse(button.dataset.appConfirm),
            )
            const state = this.$root.dataset.appHistoryState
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
         * The answer of a read for `source`, as an element, or none where the read failed, or where one for it is out still. The
         * server writes a doctype before each partial, which a template's content leaves out
         */
        async read(source, url) {
            if (source.getAttribute("aria-busy") === "true") {
                return null
            }
            source.setAttribute("aria-busy", "true")
            try {
                const response = await http.get(url)
                const template = document.createElement("template")
                template.innerHTML = response.data
                return template.content.firstElementChild
            } catch (error) {
                // One that got no answer is logged alone, as htmx leaves one unreported
                const response = error?.response
                if (response) {
                    reportFailure({
                        status: response.status,
                        contentType: response.headers?.["content-type"],
                        text: response.data,
                        path: url,
                    })
                } else {
                    console.error(`Reading ${url} got no answer`, error)
                }
                return null
            } finally {
                source.removeAttribute("aria-busy")
            }
        },
    }
}
