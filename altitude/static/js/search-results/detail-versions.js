import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { isSameVersion } from "../common/same-version.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { isStrayPress } from "../common/stray-press.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { announceLatestVersion } from "./cell-version.js"
import { askForUpload } from "./upload-dialog.js"
import { readVersionAnswer } from "./version-answer.js"
import { createVersionBar } from "./version-bar.js"

const SECTION_ID = "detailPanelVersions"
const SHOW_BUTTON = `#${SECTION_ID} [${Const.attributes.showVersion}]`
const CURRENT_BUTTON = `${SHOW_BUTTON}[aria-current]`
const UPLOAD_BUTTON = `[${Const.attributes.uploadVersion}]`
const DELETE_BUTTON = `[${Const.attributes.deleteVersion}]`
const DELETE_QUESTION = `[${Const.attributes.deleteQuestion}]`
const COMPARE_BUTTON = `[${Const.attributes.compareVersions}]`

export function leaveOlderVersion() {
    const latestEl = document.querySelector(SHOW_BUTTON)
    const shownEl = document.querySelector(CURRENT_BUTTON)
    if (!shownEl || shownEl === latestEl) {
        return false
    }
    latestEl.click()
    return true
}

export function leaveCompare() {
    const pressedEl = document.querySelector(
        `${COMPARE_BUTTON}[aria-pressed="true"]`,
    )
    pressedEl?.click()
    return Boolean(pressedEl)
}

export function closeDeleteQuestion() {
    const questionEl = document.querySelector(
        `${DELETE_QUESTION}:not([hidden])`,
    )
    if (!questionEl) {
        return false
    }
    questionEl.hidden = true
    focusBack(document.querySelector(DELETE_BUTTON), isLastPressByPointer())
    return true
}

export function createDetailVersions({ context, detailPanel, editPanel }) {
    const versionBar = createVersionBar()
    let focusDue = null
    let askedAt = 0
    let shown = { assetId: null, latestVersion: null, olderVersion: null }

    function start() {
        detailPanel.onLoaded(() => {
            markShown()
            leaveGoneVersion()
            focusLatest()
        })

        document.addEventListener("click", (event) => {
            const confirmEl = event.target.closest?.(
                `[${Const.attributes.deleteConfirm}]`,
            )
            const showEl = event.target.closest?.(SHOW_BUTTON)
            const uploadEl = event.target.closest?.(UPLOAD_BUTTON)
            if (event.target.closest?.(DELETE_BUTTON)) {
                askToDelete()
            } else if (
                event.target.closest?.(`[${Const.attributes.deleteCancel}]`)
            ) {
                closeDeleteQuestion()
            } else if (confirmEl) {
                if (!isStrayPress(event, askedAt)) {
                    closeDeleteQuestion()
                    deleteLatest(rowOf(confirmEl))
                }
            } else if (uploadEl) {
                upload(uploadEl)
            } else if (showEl) {
                pick(rowOf(showEl))
            } else if (event.target.closest?.(COMPARE_BUTTON)) {
                versionBar.toggleCompare()
            } else if (
                event.target.closest?.(`[${Const.attributes.makeLatest}]`)
            ) {
                makeLatest()
            }
        })
    }

    function show({
        assetId,
        latestVersion = null,
        olderVersion = null,
        isVideo = false,
        isCurrent = () => false,
    }) {
        shown = { assetId, latestVersion, olderVersion, isVideo, isCurrent }
        markShown()
        showBar()
    }

    function showBar() {
        versionBar.show({
            ...shown,
            change: editPanel.changeUnderWay(shown.assetId),
        })
    }

    function versionOnShow() {
        return shown.olderVersion ?? shown.latestVersion
    }

    function markShown() {
        if (!versionOnShow() || shownAssetId() !== shown.assetId) {
            return
        }
        document.querySelectorAll(SHOW_BUTTON).forEach((buttonEl) => {
            if (isOnShow(rowOf(buttonEl))) {
                buttonEl.setAttribute("aria-current", "true")
            } else {
                buttonEl.removeAttribute("aria-current")
            }
        })
    }

    function leaveGoneVersion() {
        if (
            versionOnShow() &&
            shown.assetId === shownAssetId() &&
            !document.querySelector(CURRENT_BUTTON)
        ) {
            requestVersion(rowOf(document.querySelector(SHOW_BUTTON)))
        }
    }

    async function pick(rowEl) {
        if (!isOnShow(rowEl) && (await editPanel.beforeLeave())) {
            requestVersion(rowEl)
        }
    }

    function isOnShow(rowEl) {
        const version = versionOnShow()
        return version !== null && isSameVersion(versionOf(rowEl), version)
    }

    function requestVersion(rowEl) {
        document.body.dispatchEvent(
            new CustomEvent(Const.events.showVersion, {
                detail: {
                    assetId: shownAssetId(),
                    version: versionOf(rowEl),
                    isLatest: !rowEl.previousElementSibling,
                },
            }),
        )
    }

    function sectionEl() {
        return document.getElementById(SECTION_ID)
    }

    function shownAssetId() {
        return sectionEl()?.getAttribute(Const.attributes.appAssetId)
    }

    function rowOf(el) {
        return el.closest(`[${Const.attributes.version}]`)
    }

    function numberOf(rowEl) {
        return Number(rowEl.getAttribute(Const.attributes.version))
    }

    function versionOf(rowEl) {
        const { fileKey, shownUrl, width, height } = rowEl.dataset
        return {
            version: numberOf(rowEl),
            fileKey,
            shownUrl,
            width: Number(width),
            height: Number(height),
        }
    }

    async function upload(buttonEl) {
        if (
            !(await editPanel.beforeLeave()) ||
            !mayChange("Nothing was uploaded")
        ) {
            return
        }

        const { assetId, latestVersion, olderVersion } = shown
        const { fileName } = latestVersion
        let seen = latestVersion
        await askForUpload({
            accept: buttonEl.dataset.accept,
            pageOf: (id) => `/r/${context.getRepoId()}/asset/${id}`,
            send: async ({ file, comment, ...options }) => {
                const answer = await whileLocked(
                    {
                        assetId,
                        latestVersion: seen,
                        change: "Uploading a new version…",
                    },
                    () =>
                        http.post(versionsUrl(assetId), file, {
                            params: {
                                seenVersion: seen.version,
                                seenFileKey: seen.fileKey,
                                comment,
                            },
                            headers: {
                                "Content-Type": "application/octet-stream",
                            },
                            ...options,
                        }),
                )
                const { latest, isConflict, error } = answer
                seen = latest
                announceLatestVersion({
                    assetId,
                    latest,
                    leaves: isConflict ? null : olderVersion?.version,
                })
                if (isConflict) {
                    throw error
                }
                showSuccessSnackBar(
                    `${named(`Version ${latest.version}`, { assetId, fileName })} uploaded`,
                )
            },
            failLater: (error) =>
                showFailure(
                    `Could not upload ${named("a new version", { assetId, fileName })}`,
                    error,
                ),
        })
        if (!buttonEl.isConnected) {
            focusBack(
                document.querySelector(UPLOAD_BUTTON),
                isLastPressByPointer(),
            )
        }
    }

    function askToDelete() {
        const questionEl = document.querySelector(DELETE_QUESTION)
        if (questionEl.hidden) {
            askedAt = performance.now()
        }
        questionEl.hidden = false
        questionEl.scrollIntoView({ block: "nearest" })
        focusBack(
            questionEl.querySelector(`[${Const.attributes.deleteCancel}]`),
            isLastPressByPointer(),
        )
    }

    async function deleteLatest(rowEl) {
        const assetId = shownAssetId()
        const { version, fileKey } = versionOf(rowEl)

        if (
            !(await editPanel.beforeLeave()) ||
            !mayChange(`Version ${version} was not deleted`)
        ) {
            return
        }
        const { latestVersion } = shown

        const answer = await change(
            {
                assetId,
                latestVersion,
                change: `Deleting version ${version}…`,
            },
            () =>
                http.delete(latestUrl(assetId), {
                    data: { seenVersion: version, seenFileKey: fileKey },
                }),
            {
                done: () => `Version ${version} deleted`,
                failed: () => `Could not delete version ${version}`,
            },
        )
        if (answer) {
            focusDue = { assetId, byPointer: isLastPressByPointer() }
            announceLatestVersion({ assetId, latest: answer.latest })
        }
    }

    async function makeLatest() {
        const { assetId, latestVersion: seen, olderVersion } = shown
        const { version } = olderVersion
        if (
            editPanel.changeUnderWay(assetId) ||
            !mayChange(`Version ${version} was not made the latest`)
        ) {
            return
        }

        const { fileName } = seen
        const answer = await change(
            {
                assetId,
                latestVersion: seen,
                change: `Making version ${version} the latest…`,
            },
            () =>
                http.put(latestUrl(assetId), {
                    seenVersion: seen.version,
                    seenFileKey: seen.fileKey,
                    version,
                }),
            {
                done: (made) =>
                    `${named(`Version ${version}`, { assetId, fileName })} is now the latest, as version ${made.version}`,
                failed: () =>
                    `Could not make ${named(`version ${version}`, { assetId, fileName })} the latest`,
            },
        )
        if (answer) {
            announceLatestVersion({
                assetId,
                latest: answer.latest,
                leaves: answer.isConflict ? null : version,
            })
        }
    }

    function named(words, { assetId, fileName }) {
        return shown.assetId === assetId && shown.isCurrent()
            ? words
            : `${words} of ${fileName}`
    }

    function versionsUrl(assetId) {
        return `/api/version/r/${context.getRepoId()}/asset/${assetId}`
    }

    function latestUrl(assetId) {
        return `${versionsUrl(assetId)}/latest`
    }

    function mayChange(whatWasNotDone) {
        const { assetId, latestVersion } = shown
        if (editPanel.keepsUnsavedOf(assetId)) {
            showWarningSnackBar(
                `${whatWasNotDone}, so your changes to this photo are kept`,
            )
            return false
        }
        if (editPanel.changeUnderWay(assetId)) {
            showWarningSnackBar(
                `${whatWasNotDone}: This asset is being changed. Try again shortly.`,
            )
            return false
        }
        return latestVersion !== null
    }

    async function whileLocked(lock, send) {
        const unlock = editPanel.lock(lock)
        showBar()
        try {
            return await readVersionAnswer(send())
        } finally {
            unlock()
            showBar()
        }
    }

    async function change(lock, send, { done, failed }) {
        try {
            const answer = await whileLocked(lock, send)
            if (answer.isConflict) {
                showFailure(failed(), answer.error)
            } else {
                showSuccessSnackBar(done(answer.latest))
            }
            return answer
        } catch (error) {
            showFailure(failed(), error)
            return null
        }
    }

    function showFailure(whatFailed, error) {
        const show =
            error.response?.status === 409
                ? showWarningSnackBar
                : showErrorSnackBar
        show(`${whatFailed}: ${getHttpErrorMessage(error)}`)
    }

    function focusLatest() {
        const due = focusDue
        focusDue = null
        if (
            due &&
            due.assetId === shownAssetId() &&
            document.activeElement === document.body
        ) {
            const latestEl = document.querySelector(SHOW_BUTTON)
            focusBack(
                latestEl.checkVisibility()
                    ? latestEl
                    : document.querySelector(UPLOAD_BUTTON),
                due.byPointer,
                { preventScroll: true },
            )
        }
    }

    return { start, attach: versionBar.attach, show, shown: () => shown }
}
