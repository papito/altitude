import { Alpine } from "../lib/alpine.esm.min.js"
import focusPlugin from "../lib/alpine-focus.esm.js"
import { Const } from "../constants.js"
import { createModalStore } from "../common/modal.js"
import { createSnackbarStore } from "../common/snackbar.js"

export function registerHtmlCommonBindings() {
    Alpine.plugin(focusPlugin)

    Alpine.store(Const.state.modal, createModalStore())

    Alpine.store(Const.state.imageDetailLoading, {
        value: false,
    })

    Alpine.store(Const.state.snackbar, createSnackbarStore())
}
