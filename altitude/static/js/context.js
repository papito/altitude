import { Alpine } from "./lib/alpine.esm.min.js"
import { Const } from "./constants.js"
import {
    readShownFields,
    writeShownFields,
} from "./search-results/metadata-fields.js"

export const context = {
    setRepoId: function (repoId) {
        Alpine.store(Const.context.repoId, repoId)
    },

    getRepoId: function () {
        return Alpine.store(Const.context.repoId)
    },

    holds: function (...anyOf) {
        const held = (document.body.dataset.appPermissions ?? "").split(" ")
        return anyOf.some((permission) => held.includes(permission))
    },

    hasFeature: function (feature) {
        const on = (document.body.dataset.appFeatures ?? "").split(" ")
        return on.includes(feature)
    },

    isAdmin: function () {
        return document.body.hasAttribute("data-app-admin")
    },

    recyclesHere: function () {
        return document.body.hasAttribute("data-app-recycles")
    },

    seesTriaged: function () {
        return (
            document
                .getElementById("searchPanel")
                ?.hasAttribute(Const.attributes.seesTriaged) ?? false
        )
    },

    viewVals: function () {
        const view = Alpine.store(Const.state.currentView)?.view
        // A form sends a null value as the text "null".
        return view ? { view } : {}
    },

    triagedVals: function () {
        const showsTriaged =
            Alpine.store(Const.state.currentView)?.isTriageView() ||
            Alpine.store(Const.state.searchParams)?.showsTriaged()
        return showsTriaged ? { triaged: "true" } : {}
    },

    onTriagedValsChange: function (onChange) {
        Alpine.watch(
            () => this.triagedVals().triaged ?? null,
            (now, before) => {
                // Alpine also calls back when the value stays the same.
                if (now !== before) {
                    onChange()
                }
            },
        )
    },

    getCurrentAlbumId: function () {
        return Alpine.store(Const.state.searchParams).albumId
    },

    loadMetadataFieldViewSettingsFromStore: function () {
        const fields = this.getGridMetadataFields()
        fields.clear()
        readShownFields(localStorage).forEach((name) => fields.add(name))
    },

    getGridMetadataFields: function () {
        return Alpine.store(Const.context.gridMetadataFields)
    },

    addGridMetadataField: function (fieldName) {
        this.getGridMetadataFields().add(fieldName)
        this.persistGridMetadataFields()
    },

    removeGridMetadataField: function (fieldName) {
        this.getGridMetadataFields().delete(fieldName)
        this.persistGridMetadataFields()
    },

    persistGridMetadataFields: function () {
        writeShownFields(localStorage, this.getGridMetadataFields())
    },
}
