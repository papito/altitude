/**
 * The key legend of Asset detail, the bar under the media and the panels. With no panel open the stylesheet fits the box to
 * the media, in the height that the toolbar and the legend leave. The legend's own height changes as its entries wrap.
 */
const LEGEND_ID = "detailKeys"
const HEIGHT_PROPERTY = "--detail-keys-height"

let observer = null

/** For the legend that came with a new fragment */
export function fitBoxToKeys() {
    const legendEl = document.getElementById(LEGEND_ID)
    const boxEl = legendEl.closest(".modal-box")

    const writeHeight = () => {
        // It has none while Asset detail is closed or in fullscreen
        if (legendEl.offsetHeight > 0) {
            boxEl.style.setProperty(
                HEIGHT_PROPERTY,
                `${legendEl.offsetHeight}px`,
            )
        }
    }

    observer?.disconnect()
    // In the next frame, as the height written can change the legend's own width
    observer = new ResizeObserver(() => requestAnimationFrame(writeHeight))
    observer.observe(legendEl)
}
