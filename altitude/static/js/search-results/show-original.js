import { Const } from "../constants.js"
import { loadImage } from "../common/media-loading.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { setControlHidden } from "./detail-focus.js"

const PICTURE_ID = "originalPicture"
const BUTTON = `[${Const.attributes.showOriginalToggle}]`
const LONG_PRESS_MS = 400

export function createShowOriginal() {
    let shown = {}
    let toggled = false
    let keyHeld = false
    let buttonHeld = false
    let pressedAt = 0
    let lastLoad = 0

    function start() {
        document.addEventListener("pointerdown", (event) => {
            if (event.button === 0 && event.target.closest?.(BUTTON)) {
                pressedAt = event.timeStamp
                buttonHeld = true
                render()
            }
        })
        window.addEventListener("pointerup", releaseButton)
        window.addEventListener("pointercancel", releaseButton)
        // A key released while the window has no focus sends no keyup
        window.addEventListener("blur", () => {
            holdKey(false)
            releaseButton()
        })
        document.addEventListener("click", (event) => {
            const byKeyboard = event.detail === 0
            const wasShort = event.timeStamp - pressedAt < LONG_PRESS_MS
            if (event.target.closest?.(BUTTON) && (byKeyboard || wasShort)) {
                toggled = !toggled
                render()
            }
        })
    }

    function attach() {
        shown = {}
        toggled = false
    }

    function show(next) {
        if (next.latestVersion?.shownUrl !== shown.latestVersion?.shownUrl) {
            toggled = false
        }
        shown = next
        render()
    }

    function originalUrl() {
        return shown.olderVersion ? null : shown.latestVersion?.originalUrl
    }

    function holdKey(held) {
        if (keyHeld !== held) {
            keyHeld = held
            render()
        }
    }

    function releaseButton() {
        if (buttonHeld) {
            buttonHeld = false
            render()
        }
    }

    function release() {
        if (toggled) {
            toggled = false
            render()
        }
    }

    function render() {
        syncControls()
        showPicture(false)
        const load = ++lastLoad
        const url = originalUrl()
        if (url && (toggled || keyHeld || buttonHeld)) {
            loadPicture(url, () => load === lastLoad)
        }
    }

    async function loadPicture(url, isLast) {
        try {
            await loadImage(pictureEl().querySelector("img"), url)
        } catch (error) {
            if (isLast() && shown.isCurrent()) {
                console.error("Error loading the original", error)
                toggled = false
                syncControls()
                showErrorSnackBar("Could not load version 1")
            }
            return
        }
        if (isLast()) {
            showPicture(true)
        }
    }

    function pictureEl() {
        return document.getElementById(PICTURE_ID)
    }

    function showPicture(isShown) {
        const el = pictureEl()
        if (!el) {
            return
        }
        el.hidden = !isShown
        const { latestVersion, olderVersion } = shown
        const number = (olderVersion ?? latestVersion)?.version
        const badgeEl = document.querySelector(
            `[${Const.attributes.versionBadge}]`,
        )
        badgeEl.hidden = !olderVersion && !(number > 1)
        badgeEl.textContent = isShown
            ? "Version 1, the original"
            : `Version ${number}${olderVersion ? ", not the latest" : ""}`
    }

    function syncControls() {
        const isOffered = Boolean(originalUrl())
        document.querySelectorAll(BUTTON).forEach((buttonEl) => {
            setControlHidden(buttonEl, !isOffered)
            buttonEl.setAttribute("aria-pressed", String(toggled))
        })
        document
            .querySelectorAll(`[${Const.attributes.showOriginalKey}]`)
            .forEach((keyEl) => (keyEl.hidden = !isOffered))
    }

    return { start, attach, show, holdKey, release }
}
