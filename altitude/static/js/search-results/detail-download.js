import { Const } from "../constants.js"
import { exportUrl } from "../common/content-urls.js"
import { downloadFile } from "../common/download.js"
import { reportHttpFailure } from "../common/request-failure.js"
import { http } from "../http/client.js"

export function createDetailDownload({ context, detailVersions }) {
    function start() {
        document
            .querySelectorAll(`[${Const.attributes.detailDownload}]`)
            .forEach((buttonEl) => buttonEl.addEventListener("click", download))
    }

    async function download() {
        const repoId = context.getRepoId()
        const { assetId, olderVersion } = detailVersions.shown()

        try {
            await http.post(`/htmx/export/r/${repoId}/check`, {
                scope: JSON.stringify({ assetIds: assetId }),
            })
        } catch (error) {
            reportHttpFailure(error)
            return
        }

        downloadFile(exportUrl(repoId, assetId, olderVersion))
    }

    return { start }
}
