const LEGEND_ID = "detailKeys"
const HEIGHT_PROPERTY = "--detail-keys-height"

let observer = null

export function fitBoxToKeys() {
    const legendEl = document.getElementById(LEGEND_ID)
    const boxEl = legendEl.closest(".modal-box")

    const writeHeight = () => {
        if (legendEl.offsetHeight > 0) {
            boxEl.style.setProperty(
                HEIGHT_PROPERTY,
                `${legendEl.offsetHeight}px`,
            )
        }
    }

    observer?.disconnect()
    // The height can resize the legend itself: written within the callback,
    // that is a "ResizeObserver loop" error
    observer = new ResizeObserver(() => requestAnimationFrame(writeHeight))
    observer.observe(legendEl)
}
