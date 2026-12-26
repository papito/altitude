import { copyCommand } from "./common/copy-command.js"
import {
    showInfoSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "./common/snackbar.js"
import { Const } from "./constants.js"
import { registerSettingsListeners } from "./listeners/settings.js"
import { startNavPage } from "./nav-page.js"

startNavPage()
registerSettingsListeners()

document.body.addEventListener(Const.events.backupStarted, () => {
    showInfoSnackBar("Backup started")
})

document.body.addEventListener("click", async (event) => {
    const button = event.target.closest("[data-app-copy-command]")
    if (!button) {
        return
    }
    if (await copyCommand(button.parentElement.querySelector("code"))) {
        showSuccessSnackBar("Command copied")
    } else {
        showWarningSnackBar("Copy failed. Copy the selected command manually.")
    }
})
