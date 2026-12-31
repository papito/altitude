import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { loadImage } from "../common/media-loading.js"
import { isSameVersion } from "../common/same-version.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { setControlHidden } from "./detail-focus.js"
import { createStageSplit } from "./stage-split.js"

const BAR_ID = "versionBar"
const SPLIT_ID = "versionSplit"

export function createVersionBar() {
    const split = createStageSplit({ id: SPLIT_ID })
    let shown = { olderVersion: null }
    let comparison = null

    function show(next) {
        shown = next
        if (comparison && !isStillOnShow(comparison)) {
            endCompare()
        } else if (
            comparison &&
            !isSameVersion(shown.latestVersion, comparison.latestVersion)
        ) {
            compare()
        }
        render()
    }

    function isStillOnShow({ assetId, olderVersion }) {
        return (
            shown.assetId === assetId &&
            showsAnotherFile() &&
            isSameVersion(shown.olderVersion, olderVersion)
        )
    }

    function showsAnotherFile() {
        const { olderVersion, latestVersion } = shown
        return (
            olderVersion !== null &&
            olderVersion.fileKey !== latestVersion.fileKey
        )
    }

    function render() {
        const barEl = document.getElementById(BAR_ID)
        if (!barEl) {
            return
        }
        const { olderVersion, latestVersion, isVideo, change } = shown
        const partOf = (attribute) => barEl.querySelector(`[${attribute}]`)
        setControlHidden(barEl, olderVersion === null)
        if (olderVersion) {
            partOf(Const.attributes.versionOnShow).textContent =
                `Version ${olderVersion.version} of ${latestVersion.version}`
        }
        const compareEl = partOf(Const.attributes.compareVersions)
        setControlHidden(compareEl, isVideo || !showsAnotherFile())
        compareEl.setAttribute("aria-pressed", String(comparison !== null))
        const makeLatestEl = partOf(Const.attributes.makeLatest)
        if (makeLatestEl) {
            setControlHidden(makeLatestEl, !showsAnotherFile())
            makeLatestEl.setAttribute("aria-disabled", String(Boolean(change)))
            partOf(Const.attributes.versionChange).textContent = change ?? ""
        }
    }

    function toggleCompare() {
        if (comparison) {
            endCompare()
        } else {
            compare()
        }
        render()
    }

    async function compare() {
        const compared = shown
        comparison = compared
        const isWanted = () => comparison === compared && shown.isCurrent()
        const { olderVersion, latestVersion } = compared
        const splitEl = document.getElementById(SPLIT_ID)
        const [beforeEl, afterEl] = splitEl.querySelectorAll("img")
        setLoading(true)
        try {
            await Promise.all([
                load(beforeEl, olderVersion),
                load(afterEl, latestVersion),
            ])
        } catch (error) {
            if (isWanted()) {
                console.error(error)
                endCompare()
                render()
                showErrorSnackBar(error.message)
            }
            return
        }
        if (!isWanted()) {
            return
        }
        setLoading(false)
        nameSide(splitEl, "before", olderVersion, beforeEl)
        nameSide(splitEl, "after", latestVersion, afterEl)
        split.show(true)
    }

    async function load(imgEl, { version, shownUrl }) {
        try {
            await loadImage(imgEl, shownUrl)
        } catch (cause) {
            throw new Error(`Could not load version ${version}`, { cause })
        }
    }

    function nameSide(splitEl, side, { version }, imgEl) {
        splitEl.querySelector(
            `[${Const.attributes.splitSide}="${side}"]`,
        ).textContent = `Version ${version}`
        splitEl.style.setProperty(
            `--${side}-ratio`,
            imgEl.naturalWidth / imgEl.naturalHeight,
        )
    }

    function endCompare() {
        const hadFocus = document
            .getElementById(SPLIT_ID)
            ?.contains(document.activeElement)
        if (comparison.isCurrent()) {
            setLoading(false)
        }
        comparison = null
        split.show(false)
        if (hadFocus) {
            focusBack(
                document.querySelector(`[${Const.attributes.compareVersions}]`),
                isLastPressByPointer(),
            )
        }
    }

    function setLoading(value) {
        Alpine.store(Const.state.imageDetailLoading).value = value
    }

    return { attach: split.attach, show, toggleCompare }
}
