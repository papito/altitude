const VISIBLE_SHARE = 0.8

const ROUNDING_PX = 1

export function visibleIn({
    paneBottom,
    stickyBottom,
    headers,
    thumbnails,
    total,
    isPageLeft,
}) {
    const top = Math.max(
        stickyBottom,
        ...headers
            .filter((header) => header.top <= stickyBottom + ROUNDING_PX)
            .map((header) => header.bottom),
    )
    const visible = thumbnails.filter(
        (box) =>
            Math.min(box.bottom, paneBottom) - Math.max(box.top, top) >=
            VISIBLE_SHARE * (box.bottom - box.top),
    )
    const loadedIds = new Set(thumbnails.map(({ assetId }) => assetId))

    return {
        assetIds: [...new Set(visible.map(({ assetId }) => assetId))],
        isEverything:
            !isPageLeft &&
            loadedIds.size >= total &&
            visible.length === thumbnails.length,
    }
}
