import { announcePolitely, showErrorSnackBar } from "../../common/snackbar.js"
import { getHttpErrorMessage, http } from "../../http/client.js"

const ROW = "[data-app-preset]"
const GRIP = "[data-app-preset-grip]"
const DELETE = "[data-app-preset-delete]"
const KEEP = "[data-app-preset-keep]"

// How near the list's edge a drag scrolls it, and by how much with each move of the pointer, in px
const SCROLL_EDGE = 20
const SCROLL_STEP = 10

/** Names the row's buttons by its text, or a screen reader could not tell the rows apart */
function nameButtons(row) {
    const text = row.querySelector("input").value
    row.querySelector(GRIP).ariaLabel = `Move ${text} with the arrow keys`
    row.querySelector(DELETE).ariaLabel = `Delete ${text}`
    row.querySelector(KEEP).ariaLabel = `Keep ${text}`
}

/**
 * The dialog of a Custom field. The server renders a row for each Preset (`includes/custom_field_preset`), and the DOM alone holds
 * their order and what is typed in them: `fill` reads them as the form is sent. A Preset that is stored, or a value in use that
 * becomes one, is only marked as deleted and can be kept after all. A new one is removed at once.
 */
export function customFieldForm() {
    return {
        type: "",
        isMultiple: false,
        hasPresets: false,
        types: {},
        // The save that this form came back from would have lost something, and the next one confirms it
        asksLoss: false,
        confirmedUnused: 0,
        // The user has said whether an asset can have several values, so a change of the type leaves it
        choseMultiple: false,
        // The form shows the values that assets have, or how many they are
        hasValues: false,

        init() {
            Object.assign(this, JSON.parse(this.$el.dataset.appCustomField))
            this.hasValues = Boolean(
                this.$refs.presets.querySelector(
                    ":scope > [data-app-value-in-use]:not([data-app-value-in-use=''])",
                ),
            )
            for (const row of this.$refs.presets.children) {
                nameButtons(row)
            }
            // The form was sent, and refused, before they had come
            if (this.hasPresets && !this.hasValues) {
                this.loadValues()
            }
        },

        get rules() {
            return this.types[this.type]
        },

        get valueInputType() {
            return this.type === "date" ? "date" : "text"
        },

        get valueInputMode() {
            return { number: "decimal", url: "url" }[this.type] ?? "text"
        },

        chooseType() {
            if (!this.choseMultiple) {
                this.isMultiple = this.rules.isMultipleByDefault
            }
        },

        toggleMultiple() {
            this.isMultiple = !this.isMultiple
            this.choseMultiple = true
        },

        togglePresets() {
            this.hasPresets = !this.hasPresets
            this.asksLoss = false
            if (this.hasPresets && !this.hasValues) {
                this.loadValues()
            }
        },

        /** Not an htmx request: one issued from inside a dialog is a dialog operation, whose success closes it */
        async loadValues() {
            const form = this.$root
            const url = form.dataset.appValuesUrl
            if (!url) {
                return
            }
            this.hasValues = true

            try {
                const { data } = await http.get(url, { responseType: "text" })
                // A refused save has put another form in its place, which loads its own
                if (!form.isConnected) {
                    return
                }
                const rows = document.createElement("template")
                rows.innerHTML = data
                const loaded = [...rows.content.children]
                this.hasValues = loaded.length > 0
                if (rows.content.querySelector(ROW)) {
                    loaded.forEach(nameButtons)
                    this.$refs.presets.prepend(...loaded)
                } else {
                    this.$refs.unlisted.replaceChildren(...loaded)
                }
            } catch (error) {
                if (!form.isConnected) {
                    return
                }
                this.hasValues = false
                this.hasPresets = false
                showErrorSnackBar(
                    `Could not load the values in use: ${getHttpErrorMessage(error)}`,
                )
            }
        },

        /** Called by the Add button and by Return, except a Return that ends a word in an input method */
        add(event) {
            const { added } = this.$refs
            if (event.isComposing || added.value.trim() === "") {
                return
            }
            this.appendRow(added.value)
            added.value = ""
            added.focus()
        },

        appendRow(text) {
            const row =
                this.$refs.newPreset.content.firstElementChild.cloneNode(true)
            row.querySelector("input").setAttribute("value", text)
            nameButtons(row)
            this.$refs.presets.append(row)
            row.scrollIntoView({ block: "nearest" })
        },

        onRowClick(event) {
            const row = event.target.closest(ROW)
            if (event.target.closest(DELETE)) {
                this.deleteRow(row)
            } else if (event.target.closest(KEEP)) {
                this.markDeleted(row, false)
                row.querySelector(DELETE).focus()
            }
        },

        deleteRow(row) {
            if (row.dataset.appPreset || row.dataset.appValueInUse) {
                this.markDeleted(row, true)
                row.querySelector(KEEP).focus()
                return
            }
            const next = row.nextElementSibling ?? row.previousElementSibling
            row.remove()
            const nextButton = next?.querySelector(
                "appDeleted" in next.dataset ? KEEP : DELETE,
            )
            ;(nextButton ?? this.$refs.added).focus()
        },

        markDeleted(row, isDeleted) {
            row.toggleAttribute("data-app-deleted", isDeleted)
            row.querySelector("input").disabled = isDeleted
            this.asksLoss = false
        },

        onRowInput(event) {
            nameButtons(event.target.closest(ROW))
        },

        onRowKey(event) {
            const grip = event.target.closest(GRIP)
            const step = { ArrowUp: -1, ArrowDown: 1 }[event.key]
            if (!grip || !step) {
                return
            }
            event.preventDefault()
            const row = grip.closest(ROW)
            const other =
                step < 0 ? row.previousElementSibling : row.nextElementSibling
            if (!other) {
                return
            }
            // The neighbor moves, so the row keeps the focus
            row[step < 0 ? "after" : "before"](other)
            row.scrollIntoView({ block: "nearest" })
            const rows = [...this.$refs.presets.children]
            const text = row.querySelector("input").value
            announcePolitely(
                `${text}, ${rows.indexOf(row) + 1} of ${rows.length}`,
            )
        },

        /** Drags the row by its grip, by a mouse or a finger: it changes places with each row that the pointer passes */
        onGripPress(event) {
            const row = event.target.closest(GRIP)?.closest(ROW)
            if (!row || event.button !== 0) {
                return
            }
            event.preventDefault()
            const list = this.$refs.presets
            const ending = new AbortController()
            const { signal } = ending
            row.classList.add("moving")

            const move = ({ clientY }) => {
                const { top, bottom } = list.getBoundingClientRect()
                if (clientY > bottom - SCROLL_EDGE) {
                    list.scrollTop += SCROLL_STEP
                } else if (clientY < top + SCROLL_EDGE) {
                    list.scrollTop -= SCROLL_STEP
                }
                const passed = [...list.children].find((other) => {
                    const box = other.getBoundingClientRect()
                    const middle = box.top + box.height / 2
                    const isAfter =
                        row.compareDocumentPosition(other) &
                        Node.DOCUMENT_POSITION_FOLLOWING
                    return (
                        other !== row &&
                        (isAfter
                            ? clientY > middle && clientY < box.bottom
                            : clientY < middle && clientY > box.top)
                    )
                })
                if (passed) {
                    const isAfter =
                        row.compareDocumentPosition(passed) &
                        Node.DOCUMENT_POSITION_FOLLOWING
                    passed[isAfter ? "after" : "before"](row)
                }
            }
            const end = () => {
                ending.abort()
                row.classList.remove("moving")
            }
            window.addEventListener("pointermove", move, { signal })
            window.addEventListener("pointerup", end, { signal })
            window.addEventListener("pointercancel", end, { signal })
        },

        /** Adds to the form's data, as it is sent, what no input of it holds, under the names in `Api.Field.CustomField` */
        fill(formData) {
            const { added, presets } = this.$refs
            if (this.hasPresets && added.value.trim() !== "") {
                this.appendRow(added.value)
                added.value = ""
            }
            const rows = [...presets.children].map((row) => ({
                presetId: row.dataset.appPreset,
                valueInUse: row.dataset.appValueInUse,
                text: row.querySelector("input").value,
                isDeleted: "appDeleted" in row.dataset,
                confirmed: this.asksLoss ? Number(row.dataset.appConfirmed) : 0,
            }))
            const { canBeMultiple, canHavePresets } = this.rules
            formData.set("isMultiple", canBeMultiple && this.isMultiple)
            formData.set("choseMultiple", this.choseMultiple)
            formData.set("hasPresets", canHavePresets && this.hasPresets)
            formData.set("presets", JSON.stringify(rows))
            formData.set(
                "confirmedUnused",
                this.asksLoss ? this.confirmedUnused : 0,
            )
        },
    }
}
