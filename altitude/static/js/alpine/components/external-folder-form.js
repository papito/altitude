export function proposedName(path) {
    return path.trim().split(/[\\/]/).filter(Boolean).at(-1) ?? ""
}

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
