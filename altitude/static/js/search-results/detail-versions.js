import { Const } from "../constants.js"
import { askInDialog } from "../common/choice-dialog.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { announceLatestVersion } from "./cell-version.js"

const SECTION_ID = "detailPanelVersions"
const DIALOG_ID = "deleteVersionDialog"

export function createDetailVersions({ context, detailPanel, editPanel }) {
    const deleting = new Set()
    let focusDue = null

    function start() {
        detailPanel.onLoaded(focusLatest)

        document.addEventListener("click", (event) => {
            const buttonEl = event.target.closest?.(
                `[${Const.attributes.deleteVersion}]`,
            )
            if (buttonEl) {
                deleteLatest(buttonEl)
            }
        })
    }

    function sectionEl() {
        return document.getElementById(SECTION_ID)
    }

    function shownAssetId() {
        return sectionEl()?.getAttribute(Const.attributes.appAssetId)
    }

    function numberOf(rowEl) {
        return Number(rowEl.getAttribute(Const.attributes.version))
    }

    async function deleteLatest(buttonEl) {
        const assetId = shownAssetId()
        const rowEl = buttonEl.closest(`[${Const.attributes.version}]`)
        const version = numberOf(rowEl)
        const fileKey = rowEl.getAttribute(Const.attributes.fileKey)
        const versionBefore = numberOf(rowEl.nextElementSibling)

        if (deleting.has(assetId) || !(await editPanel.beforeLeave())) {
            return
        }
        if (editPanel.keepsUnsavedOf(assetId)) {
            showWarningSnackBar(
                `Version ${version} was not deleted, so your changes to this photo are kept`,
            )
            return
        }
        if (!(await confirms({ version, versionBefore }))) {
            return
        }

        deleting.add(assetId)
        try {
            const { data: latest } = await http.delete(
                `/api/version/r/${context.getRepoId()}/asset/${assetId}/latest`,
                { data: { seenVersion: version, seenFileKey: fileKey } },
            )
            showSuccessSnackBar(`Version ${version} deleted`)
            showLatest({ assetId, latest })
        } catch (error) {
            const { status, data } = error.response ?? {}
            const show =
                status === 409 ? showWarningSnackBar : showErrorSnackBar
            show(
                `Could not delete version ${version}: ${getHttpErrorMessage(error)}`,
            )
            if (data?.state) {
                showLatest({ assetId, latest: data.state })
            }
        } finally {
            deleting.delete(assetId)
        }
    }

    async function confirms({ version, versionBefore }) {
        const dialogEl = document.getElementById(DIALOG_ID)
        dialogEl.querySelector(
            `[${Const.attributes.deleteVersionMessage}]`,
        ).textContent =
            `Delete version ${version}? Version ${versionBefore} will be the latest again. This can’t be undone.`
        const choice = await askInDialog(dialogEl, { destructive: "delete" })
        return choice === "delete"
    }

    function showLatest({ assetId, latest }) {
        focusDue = { assetId, byPointer: isLastPressByPointer() }
        announceLatestVersion({ assetId, latest })
    }

    function focusLatest() {
        const due = focusDue
        focusDue = null
        if (
            due &&
            due.assetId === shownAssetId() &&
            document.activeElement === document.body
        ) {
            focusBack(
                sectionEl().querySelector(`[${Const.attributes.version}]`),
                due.byPointer,
                { preventScroll: true },
            )
        }
    }

    return { start }
}
