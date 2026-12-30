import { getModalOpenSource, ModalHost, openModal } from "../common/modal.js"
import { parseEdit } from "../edit/edit-stage.js"
import { fitBoxToKeys } from "../search-results/detail-keys.js"

export function hydrateImageDetailFragment({
    fragmentEl,
    coordinator,
    detailPanel,
    detailFullscreen,
    editStage,
    editPanel,
}) {
    if (fragmentEl.dataset.appImageDetailBound === "true") {
        return
    }

    fragmentEl.dataset.appImageDetailBound = "true"

    const imgEl = fragmentEl.querySelector("img")
    const videoEl = fragmentEl.querySelector("video")
    if (!imgEl || !videoEl) {
        return
    }

    const openId = openModal({
        host: ModalHost.assetDetail,
        title: fragmentEl.dataset.appImageDetailTitle,
    })

    detailPanel.attach(fragmentEl)
    detailFullscreen.attach(fragmentEl)
    fitBoxToKeys()
    editStage.attach(fragmentEl)
    editPanel.attach(fragmentEl)

    coordinator.showMedia({
        openId,
        imgEl,
        videoEl,
        mediaType: fragmentEl.dataset.appImageDetailMediaType,
        url: fragmentEl.dataset.appImageDetailUrl,
        title: fragmentEl.dataset.appImageDetailTitle,
        width: Number(fragmentEl.dataset.appImageDetailWidth),
        height: Number(fragmentEl.dataset.appImageDetailHeight),
        assetId: fragmentEl.dataset.appImageDetailAssetId,
        edit: parseEdit(fragmentEl.dataset.appImageDetailEdit),
        editable: fragmentEl.dataset.appImageDetailEditable === "true",
        editRefusal: fragmentEl.dataset.appImageDetailEditRefusal ?? null,
        fileKey: fragmentEl.dataset.appImageDetailFileKey,
        isExternal: fragmentEl.dataset.appImageDetailExternal === "true",
        isOriginalAway:
            fragmentEl.dataset.appImageDetailOriginalUnavailable === "true",
        stack: JSON.parse(fragmentEl.dataset.appImageDetailStack ?? "null"),
        cellEl: getModalOpenSource()?.closest?.(".cell") ?? null,
    })
}
