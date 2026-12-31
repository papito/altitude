import { Const } from "../constants.js"
import { http } from "../http/client.js"
import { partOf } from "./detail-editing.js"

export const versionComments = {
    attribute: Const.attributes.versionComment,

    requestOf(fieldEl, comment) {
        const url = fieldEl.getAttribute(Const.attributes.versionComment)
        const rowEl = fieldEl.closest(`[${Const.attributes.version}]`)
        const version = Number(rowEl.getAttribute(Const.attributes.version))
        const { fileKey } = rowEl.dataset
        return (config) => http.put(url, { version, fileKey, comment }, config)
    },

    read({ comment }) {
        const text = comment ?? ""
        return {
            input: { defaultValue: text },
            showIn(fieldEl) {
                partOf(fieldEl, "shown").textContent = text
                return true
            },
        }
    },
}
