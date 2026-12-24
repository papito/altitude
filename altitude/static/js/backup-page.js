import { showSuccessSnackBar, showWarningSnackBar } from "./common/snackbar.js"
import { Const } from "./constants.js"
import { registerSettingsListeners } from "./listeners/settings.js"
import { startNavPage } from "./nav-page.js"

/**
 * The Backup page. Its form, its status and its list are htmx's alone, and the status is read again by itself while a
 * backup runs (`htmx/backup_status`).
 */
startNavPage()
registerSettingsListeners()

document.body.addEventListener(Const.events.backupStarted, () => {
    showSuccessSnackBar("Backup started")
})

document.body.addEventListener("click", (event) => {
    const button = event.target.closest("[data-app-copy-command]")
    if (button) {
        copyCommand(button.parentElement.querySelector("code"))
    }
})

/** Leaves the command selected, so that it can still be copied by hand where the browser refuses */
async function copyCommand(command) {
    getSelection().selectAllChildren(command)
    try {
        // Over plain HTTP, but for localhost, a browser has no `navigator.clipboard`
        if (navigator.clipboard) {
            await navigator.clipboard.writeText(command.textContent)
        } else if (!document.execCommand("copy")) {
            throw new Error("The browser refused the copy command")
        }
        showSuccessSnackBar("Command copied")
    } catch (error) {
        console.error("The command could not be copied", error)
        showWarningSnackBar(
            "The command could not be copied. It is selected, so you can copy it yourself.",
        )
    }
}
