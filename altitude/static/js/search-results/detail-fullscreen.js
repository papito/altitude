import { Const } from "../constants.js"
import { raiseSnackbar } from "../common/snackbar.js"

const CONTAINER_ID = "imageDetailModalContainer"

export function createDetailFullscreen() {
    function containerEl() {
        return document.getElementById(CONTAINER_ID)
    }

    function isFullscreen() {
        const fullscreenEl = document.fullscreenElement
        return Boolean(fullscreenEl && fullscreenEl === containerEl())
    }

    function start() {
        const toggleEls = document.querySelectorAll(
            `[${Const.attributes.fullscreenToggle}]`,
        )

        if (!document.fullscreenEnabled) {
            toggleEls.forEach((buttonEl) => buttonEl.remove())
            return
        }

        toggleEls.forEach((buttonEl) =>
            buttonEl.addEventListener("click", toggle),
        )

        document.addEventListener("fullscreenchange", () => {
            syncToggleButtons()
            if (isFullscreen()) {
                // The fullscreen element covers the popovers open before it
                raiseSnackbar()
            }
        })
    }

    function attach(fragmentEl) {
        if (!document.fullscreenEnabled) {
            document
                .querySelectorAll(`[${Const.attributes.fullscreenKey}]`)
                .forEach((keyEl) => keyEl.remove())
        }

        const playerEl = fragmentEl.querySelector("media-controller")
        if (!playerEl) {
            return
        }

        // Set before the element is defined, this would shadow its setter
        customElements.whenDefined("media-controller").then(() => {
            if (playerEl.isConnected) {
                playerEl.fullscreenElement = containerEl()
            }
        })
    }

    function toggle() {
        if (document.fullscreenElement) {
            document.exitFullscreen().catch(() => {})
            return
        }

        const el = containerEl()
        if (!el || !document.fullscreenEnabled) {
            return
        }

        el.requestFullscreen().catch((error) => {
            console.debug(`Fullscreen was refused: ${error.message}`)
        })
    }

    function syncToggleButtons() {
        document
            .querySelectorAll(`[${Const.attributes.fullscreenToggle}]`)
            .forEach((buttonEl) =>
                buttonEl.setAttribute("aria-pressed", String(isFullscreen())),
            )
    }

    return { start, attach, toggle, isFullscreen }
}
