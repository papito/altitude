import { Const } from "../constants.js"
import { showSuccessSnackBar } from "../common/snackbar.js"

/**
 * A password change revoked the account's sessions, closing their sockets with 1008, which `hx-ws` does
 * not reconnect on; the new cookie is set by now, so the page's sockets reconnect here.
 */
export function registerAccountListeners() {
    document.body.addEventListener(Const.events.passwordChanged, (event) => {
        showSuccessSnackBar(
            event.detail?.message ?? "Your password has been changed.",
        )
        reconnectSockets()
    })
}

/** Swapping an `hx-ws:connect` element for a copy of itself closes the old socket and connects the copy */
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

/** The Users page's cards are read again under the tab and filter shown */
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

/**
 * User Preferences' list of shortcuts is read again after a change. A morph keeps the focused keys in place, where
 * replacing the list would let the browser's scroll anchoring follow them to the bottom of the page. Focus lost with
 * a row's Reset goes to the keys of the shortcut changed, or after Reset all to the first's.
 */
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
