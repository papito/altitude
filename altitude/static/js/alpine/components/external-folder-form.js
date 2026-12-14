/** The name proposed for a directory: the last part of its path, as either system writes one */
export function proposedName(path) {
    return path.trim().split(/[\\/]/).filter(Boolean).at(-1) ?? ""
}

/**
 * The form of an External folder (`htmx/external_folder_form`): while one is added, its name is the last part of the path until the
 * person types one, and again once they have emptied the field. A form that comes back with errors goes on as it was.
 */
export function externalFolderForm() {
    return {
        proposes: false,

        init() {
            const { path, name } = this.$refs
            this.proposes =
                this.$el.dataset.appProposesName === "true" &&
                ["", proposedName(path.value)].includes(name.value)
        },

        proposeName() {
            if (this.proposes) {
                this.$refs.name.value = proposedName(this.$refs.path.value)
            }
        },

        onNameInput() {
            this.proposes =
                this.$root.dataset.appProposesName === "true" &&
                this.$refs.name.value === ""
        },
    }
}
