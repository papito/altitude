import {
    heldModifiersOf,
    keysOf,
    keysText,
} from "../../common/shortcut-keys.js"

export function shortcutEditor() {
    return {
        now: "",
        defaultKeys: "",
        pressed: null,
        held: [],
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

        pressDefault() {
            this.pressed = this.defaultKeys
            this.held = []
            this.$el.querySelector("[data-app-shortcut-field]")?.focus()
        },
    }
}
