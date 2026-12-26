import { showErrorSnackBar } from "../../common/snackbar.js"
import { getHttpErrorMessage, http } from "../../http/client.js"

const SAVE = "Save"
const SAVE_AND_DELETE = "Save and delete imported files"

export function watchFolderForm() {
    return {
        keepsStructure: false,
        deletesImported: false,
        noticesAsked: 0,

        init() {
            this.keepsStructure = this.$el.dataset.appKeepsStructure === "true"
            this.deletesImported =
                this.$el.dataset.appDeletesImported === "true"
        },

        get saveLabel() {
            return this.deletesImported ? SAVE_AND_DELETE : SAVE
        },

        toggleKeepsStructure() {
            this.keepsStructure = !this.keepsStructure
        },

        toggleDeletesImported() {
            this.deletesImported = !this.deletesImported
            if (this.deletesImported) {
                this.loadNotice()
            }
        },

        onPathChange() {
            if (this.deletesImported) {
                this.loadNotice()
            }
        },

        async loadNotice() {
            const params = { path: this.$refs.path.value }
            if (this.$refs.watchFolderId) {
                params.watchFolderId = this.$refs.watchFolderId.value
            }
            const asked = ++this.noticesAsked

            try {
                const response = await http.get(
                    this.$root.dataset.appNoticeUrl,
                    { params },
                )
                if (asked === this.noticesAsked) {
                    this.$refs.notice.innerHTML = response.data
                }
            } catch (error) {
                showErrorSnackBar(
                    `Could not count the files in this folder: ${getHttpErrorMessage(error)}`,
                )
            }
        },
    }
}
