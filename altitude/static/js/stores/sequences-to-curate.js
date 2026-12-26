import { Const } from "../constants.js"
import { context } from "../context.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"

function sequencesText(count) {
    return count === 1 ? "1 sequence" : `${count} sequences`
}

export function createSequencesToCurateStore() {
    let latestRead = 0

    return {
        count: null,

        get hasAny() {
            return this.count > 0
        },

        get label() {
            return this.count === 1
                ? "Curate 1 sequence"
                : `Curate all ${this.count} sequences`
        },

        get remaining() {
            if (this.count === null) {
                return ""
            }
            return this.count === 0
                ? "No sequences left"
                : `${sequencesText(this.count)} left`
        },

        async refresh() {
            if (
                !context.hasFeature(Const.features.triage) ||
                !context.holds(
                    Const.permission.curateOwn,
                    Const.permission.curateAll,
                )
            ) {
                return
            }

            const read = ++latestRead

            try {
                const response = await http.get(
                    `/api/curation/r/${context.getRepoId()}/count`,
                    { timeout: Const.http.requestTimeoutMs },
                )
                if (read === latestRead) {
                    this.count = response.data.count
                }
            } catch (error) {
                showErrorSnackBar(
                    `Couldn’t load the Curation queue: ${getHttpErrorMessage(error)}`,
                )
            }
        },
    }
}
