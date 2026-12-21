import {
    heldModifiersOf,
    keysOf,
    keysText,
} from "../../common/shortcut-keys.js"

/**
 * The Change shortcut dialog's field (`htmx/change_shortcut_dialog`): it records a press, which the keys taken
 * where the shortcut is live, each a template of the dialog with its words, turn into a swap or a refusal.
 * Esc closes the dialog and Tab moves on, so the field takes neither. Enter saves, so no shortcut can be
 * given it here, and Backspace clears the press for another. A modifier alone shows while it is held, and the
 * repeats of a held key are dropped.
 */
export function shortcutEditor() {
    return {
        now: "",
        defaultKeys: "",
        // The keys pressed, null until a press
        pressed: null,
        held: [],
        // Keys another shortcut has here, to `{ swap, html }`
        taken: {},

        init() {
            const data = this.$el.dataset
            this.now = data.appShortcutNow
            this.defaultKeys = data.appShortcutDefault
            this.pressed = data.appShortcutPressed ?? null
            this.$el
                .querySelectorAll("template[data-app-shortcut-taken]")
                .forEach((templateEl) => {
                    this.taken[templateEl.dataset.appShortcutTaken] = {
                        swap: templateEl.hasAttribute("data-app-shortcut-swap"),
                        html: templateEl.innerHTML,
                    }
                })
        },

        /** idle (no press yet), same (its keys now), free, swap or refused */
        get verdict() {
            if (this.pressed === null) {
                return "idle"
            }
            if (this.pressed === this.now) {
                return "same"
            }
            const taken = this.taken[this.pressed]
            if (!taken) {
                return "free"
            }
            return taken.swap ? "swap" : "refused"
        },

        get message() {
            return this.taken[this.pressed]?.html ?? ""
        },

        get usable() {
            return this.verdict === "free" || this.verdict === "swap"
        },

        get fieldText() {
            if (this.pressed !== null) {
                return keysText(this.pressed)
            }
            return this.held.length ? `${keysText(this.held.join(" "))}+…` : ""
        },

        record(event) {
            if (event.key === "Escape" || event.key === "Tab") {
                return
            }
            // Keeps the press from the page's own shortcuts and Enter from sending keys the dialog refuses
            event.preventDefault()
            event.stopPropagation()
            if (event.repeat) {
                return
            }
            if (event.key === "Backspace") {
                this.pressed = null
                this.held = []
                return
            }
            if (event.key === "Enter") {
                if (this.usable) {
                    event.target.form.requestSubmit()
                }
                return
            }
            const keys = keysOf(event)
            if (keys) {
                this.pressed = keys
                this.held = []
            } else {
                this.held = heldModifiersOf(event)
            }
        },

        release(event) {
            if (this.pressed === null) {
                this.held = heldModifiersOf(event)
            }
        },

        /** Reset's link while another shortcut has the default: the field shows what pressing it comes to */
        pressDefault() {
            this.pressed = this.defaultKeys
            this.held = []
            this.$el.querySelector("[data-app-shortcut-field]")?.focus()
        },
    }
}
