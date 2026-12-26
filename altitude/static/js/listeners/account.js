import { Const } from "../constants.js"
import { showSuccessSnackBar } from "../common/snackbar.js"

export function registerAccountListeners() {
    document.body.addEventListener(Const.events.passwordChanged, (event) => {
        showSuccessSnackBar(
            event.detail?.message ?? "Your password has been changed.",
        )
        reconnectSockets()
    })
}

// A password change closes the account's sockets with code 1008, after which
// hx-ws does not reconnect. A copy of the element opens a new socket.
function reconnectSockets() {
    document.querySelectorAll("[hx-ws\\:connect]").forEach((el) => {
        htmx.swap({
            sourceElement: el,
            target: el,
            swap: "outerHTML",
            text: el.outerHTML,
            transition: false,
        })
    })
}

export function registerUsersListeners() {
    document.body.addEventListener(Const.events.accountsChanged, (event) => {
        if (event.detail?.message) {
            showSuccessSnackBar(event.detail.message)
        }
        const url = document.querySelector("[data-app-accounts-url]")?.dataset
            .appAccountsUrl
        if (url) {
            htmx.ajax("GET", url, { target: "#accounts", swap: "outerHTML" })
        }
    })
}

export function registerShortcutListeners() {
    document.body.addEventListener(
        Const.events.shortcutsChanged,
        async (event) => {
            showSuccessSnackBar(event.detail.message)
            const target = document.getElementById("shortcuts")
            const url = target?.dataset.appShortcutsUrl
            if (!url) {
                return
            }
            const hadFocus = target.contains(document.activeElement)
            // With `outerHTML`, the browser's scroll anchoring would jump to
            // the bottom of the page
            await htmx.ajax("GET", url, { target, swap: "outerMorph" })
            if (hadFocus || document.activeElement === document.body) {
                const keysEl = event.detail.shortcut
                    ? document.getElementById(
                          `shortcut-${event.detail.shortcut}`,
                      )
                    : document.querySelector("[data-app-shortcut-keys]")
                keysEl?.focus()
            }
        },
    )
}
