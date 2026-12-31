import { Const } from "../constants.js"
import { exportUrl } from "../common/content-urls.js"
import { downloadFile } from "../common/download.js"
import { reportHttpFailure } from "../common/request-failure.js"
import { http } from "../http/client.js"

export function createDetailDownload({ context }) {
    function start() {
        document.addEventListener("click", (event) => {
            const buttonEl = event.target.closest?.(
                `[${Const.attributes.detailDownload}]`,
            )
            if (buttonEl) {
                download(buttonEl)
            }
        })
    }

    async function download(buttonEl) {
        const repoId = context.getRepoId()
        const assetId = buttonEl
            .closest(`[${Const.attributes.appAssetId}]`)
            .getAttribute(Const.attributes.appAssetId)
        const rowEl = buttonEl.closest(`[${Const.attributes.version}]`)
        const version = rowEl && {
            version: rowEl.getAttribute(Const.attributes.version),
            fileKey: rowEl.dataset.fileKey,
        }

        try {
            await http.post(`/htmx/export/r/${repoId}/check`, {
                scope: JSON.stringify({ assetIds: assetId }),
            })
        } catch (error) {
            reportHttpFailure(error)
            return
        }

        downloadFile(exportUrl(repoId, assetId, version))
    }

    return { start }
}
