import { Const } from "../constants.js"
import { previewSources, repointImage } from "../common/content-urls.js"
import { cellsOf, thumbnailOf } from "./cells.js"

const NAME_TAIL_LENGTH = 9

export function announceLatestVersion({ assetId, latest, leaves = null }) {
    document.body.dispatchEvent(
        new CustomEvent(Const.events.latestVersionChanged, {
            detail: { assetId, latest, leaves },
        }),
    )
}

export function isVersionInGrid({ assetId, fileKey }) {
    return cellsOf(assetId).every(
        (cellEl) => imageOf(thumbnailOf(cellEl)).dataset.fileKey === fileKey,
    )
}

export function showVersionInGrid({ repoId, assetId, latest }) {
    for (const cellEl of cellsOf(assetId)) {
        const thumbnailEl = thumbnailOf(cellEl)
        thumbnailEl.querySelector(".preview-pending")?.remove()
        const imgEl = imageOf(thumbnailEl)
        imgEl.dataset.fileKey = latest.fileKey
        imgEl.alt = latest.fileName
        repointImage(imgEl, previewSources(repoId, assetId, latest.fileKey))

        const metadataEl = cellEl.querySelector(":scope > .metadata")
        if (metadataEl) {
            showName(metadataEl.querySelector(".fileName"), latest.fileName)
            const dimensions = `${latest.width} x ${latest.height}`
            showFact(metadataEl.querySelector(".dimensions"), {
                title: `${dimensions}px`,
                text: `${dimensions} px`,
            })
            showFact(metadataEl.querySelector(".fileSize"), {
                title: latest.fileSize,
                text: latest.fileSize,
            })
        }
    }
}

function imageOf(thumbnailEl) {
    return thumbnailEl.querySelector("img[data-asset-id]")
}

function showName(rowEl, fileName) {
    rowEl.title = fileName
    const parts = {
        ".visually-hidden": `File: ${fileName}`,
        ".stem": fileName.slice(0, -NAME_TAIL_LENGTH),
        ".tail": fileName.slice(-NAME_TAIL_LENGTH),
    }
    for (const [selector, text] of Object.entries(parts)) {
        rowEl.querySelector(selector).textContent = text
    }
}

function showFact(rowEl, { title, text }) {
    rowEl.title = title
    rowEl.lastChild.textContent = ` ${text}`
}
