export const Const = {
    views: {
        repository: "repository",
        triage: "triage",
        trashbin: "trashbin",
    },

    // The Features of a Library (`models/Feature.apiValue`), as the body's `data-app-features` lists those that are on
    features: {
        triage: "triage",
        folders: "folders",
        albums: "albums",
        locations: "locations",
        people: "people",
    },

    // The Permissions scripts ask about (`context.holds`), by their server `Permission` names
    permission: {
        curateOwn: "CurateOwn",
        curateAll: "CurateAll",
        organize: "Organize",
        recycle: "Recycle",
    },

    // The explorer's side of the results, as `data-dock-side` on <html> names it
    dockSides: {
        left: "left",
        right: "right",
        top: "top",
        bottom: "bottom",
    },

    /**
     * Custom event names, dispatched on `document.body`. Templates name the same strings verbatim
     * in `data-app-success-event` attributes and `$dispatch(...)` calls, so a rename touches both.
     */
    events: {
        folderMoved: "FOLDER_MOVED_EVENT",
        folderRenamed: "FOLDER_RENAMED_EVENT",
        // The Move to menu's Folder: opens the Move to folder dialog on the picked assets, or after Select all on everything the
        // search matches but the Exclusions
        batchMoveToFolderRequested: "BATCH_MOVE_TO_FOLDER_REQUESTED_EVENT",
        // The move that dialog confirmed was carried out. `detail.folderPath` holds the IDs of the folders from the root folder's
        // down to the one chosen, or to the parent of a new one, and what moved is `detail.assetIds` or `detail.search`. The
        // server adds the numbers and the Undo `batchOpDone` carries, what the folder is called (`detail.name`, none for the root
        // folder) and of a new one `detail.newFolder`, its `id` and its name in `adoptedNames` where it was adopted. The page then
        // announces that one too, by `folderAdded`
        assetsMovedToFolder: "ASSETS_MOVED_TO_FOLDER_EVENT",
        batchAssetsRecycled: "BATCH_ASSETS_RECYCLED_EVENT",
        batchAssetsPurged: "BATCH_ASSETS_PURGED_EVENT",
        batchAssetsRestored: "BATCH_ASSETS_RESTORED_EVENT",
        // The Tools menu's Shift Created Date
        batchShiftDateRequested: "BATCH_SHIFT_DATE_REQUESTED_EVENT",
        // An asset was dropped on a field or a value of the Fields tab, or a value on an asset: `detail.assetId`, `detail.field`
        // and, but for a field whose values are typed, `detail.value`, as the list of the tab has them
        fieldValueDropped: "FIELD_VALUE_DROPPED_EVENT",
        batchEditFieldsRequested: "BATCH_EDIT_FIELDS_REQUESTED_EVENT",
        // Stack the picked assets, and end the Stacks that they are in
        batchStackRequested: "BATCH_STACK_REQUESTED_EVENT",
        batchUnstackRequested: "BATCH_UNSTACK_REQUESTED_EVENT",
        // The Tools menu's Export
        batchExportRequested: "BATCH_EXPORT_REQUESTED_EVENT",
        // "Select all" beside the results' total, or Ctrl/Cmd+A, whose event says in `detail.repeat` that the key is held. The
        // listener cancels it where the page takes it, and `global.js` then keeps the key from the browser
        selectAllRequested: "SELECT_ALL_REQUESTED_EVENT",
        assetMoved: "ASSET_MOVED_EVENT",
        assetTrashed: "ASSET_TRASHED_EVENT",
        trashPurged: "TRASH_PURGED_EVENT",
        folderDeleted: "FOLDER_DELETED_EVENT",
        // Folders were added in the folder `detail.parentId`, by the explorer's Add folder, or one with a move. The server names
        // the Triaged folders that were adopted instead (`detail.adoptedNames`, empty for none)
        folderAdded: "FOLDER_ADDED_EVENT",
        albumAdded: "ALBUM_ADDED_EVENT",
        albumRenamed: "ALBUM_RENAMED_EVENT",
        albumDeleted: "ALBUM_DELETED_EVENT",
        assetAddedToAlbum: "ASSET_ADDED_TO_ALBUM_EVENT",
        batchAssetsRemovedFromAlbum: "BATCH_ASSETS_REMOVED_FROM_ALBUM_EVENT",
        batchAddToAlbumRequested: "BATCH_ADD_TO_ALBUM_REQUESTED_EVENT",
        assetsAddedToAlbum: "ASSETS_ADDED_TO_ALBUM_EVENT",
        locationAdded: "LOCATION_ADDED_EVENT",
        categoryAdded: "CATEGORY_ADDED_EVENT",
        locationRenamed: "LOCATION_RENAMED_EVENT",
        locationMoved: "LOCATION_MOVED_EVENT",
        locationDeleted: "LOCATION_DELETED_EVENT",
        assetAddedToLocation: "ASSET_ADDED_TO_LOCATION_EVENT",
        batchAssetsRemovedFromLocation:
            "BATCH_ASSETS_REMOVED_FROM_LOCATION_EVENT",
        batchAddToLocationRequested: "BATCH_ADD_TO_LOCATION_REQUESTED_EVENT",
        assetsAddedToLocation: "ASSETS_ADDED_TO_LOCATION_EVENT",
        personMerged: "PERSON_MERGED_EVENT",
        // The Merge people modal's merge failed: `detail.failure`, as `reportFailure` takes it, and `detail.close()`
        personMergeFailed: "PERSON_MERGE_FAILED_EVENT",
        confirmPersonMerge: "CONFIRM_PERSON_MERGE_EVENT",
        personNameEdited: "PERSON_NAME_EDITED_EVENT",
        personMarkedAsBadMatch: "PERSON_MARKED_AS_BAD_MATCH_EVENT",
        personCoverFaceSet: "PERSON_COVER_FACE_SET_EVENT",
        // Any change to a Person or to a Face's Person; the People tab reloads its panes. With `detail.countsOnly`, a
        // change to assets, which can change only the counts of People
        peopleChanged: "PEOPLE_CHANGED_EVENT",
        // The Undo of a "Not the same person", on the merge suggestions' host: `detail.personId` is suggested again
        mergeSuggestionBack: "MERGE_SUGGESTION_BACK_EVENT",
        // The Change combobox picked a Person (`detail.personId`) or a new name (`detail.name`) for `detail.faceId`;
        // `detail.byPointer` says whether a pointer opened the Change
        facePersonPicked: "FACE_PERSON_PICKED_EVENT",
        // The Change combobox's X: the row of `detail.faceId` reverts, with nothing selected (`detail.byPointer` as above)
        faceChangeCancelled: "FACE_CHANGE_CANCELLED_EVENT",
        showNext: "SHOW_NEXT_EVENT",
        showPrevious: "SHOW_PREVIOUS_EVENT",
        togglePlayback: "TOGGLE_PLAYBACK_EVENT",
        // `m` in Asset detail
        toggleDetailPanel: "TOGGLE_DETAIL_PANEL_EVENT",
        // `p` in Asset detail
        toggleFaceHighlights: "TOGGLE_FACE_HIGHLIGHTS_EVENT",
        // A press of the thumbnail of a Stack's primary, in the Detail panel's Stack row
        showStackPrimary: "SHOW_STACK_PRIMARY_EVENT",
        // `f` in Asset detail
        toggleFullscreen: "TOGGLE_FULLSCREEN_EVENT",
        // `\` pressed (`detail.held` true) or released in Asset detail: Show original while held, on an edited asset
        showOriginalHeld: "SHOW_ORIGINAL_HELD_EVENT",
        // `e` in Asset detail
        toggleEditPanel: "TOGGLE_EDIT_PANEL_EVENT",
        // `c` with the Edit panel open
        toggleCropTool: "TOGGLE_CROP_TOOL_EVENT",
        // In the Crop tool: `o` cycles the guide, `x` swaps the aspect's orientation
        cycleCropGuide: "CYCLE_CROP_GUIDE_EVENT",
        swapCropAspect: "SWAP_CROP_ASPECT_EVENT",
        // Enter with the Edit panel's changes held
        editDone: "EDIT_DONE_EVENT",
        // Ctrl/Cmd+Z, and Ctrl/Cmd+Shift+Z or Ctrl+Y, with the Edit panel open
        undoEdit: "UNDO_EDIT_EVENT",
        redoEdit: "REDO_EDIT_EVENT",
        settingsSaved: "SETTINGS_SAVED_EVENT",
        // Back up now started a backup
        backupStarted: "BACKUP_STARTED_EVENT",
        // An account was added, changed or deleted; `detail.message` says which
        accountsChanged: "ACCOUNTS_CHANGED_EVENT",
        // A Custom field was added, changed or deleted; `detail.message` says which
        customFieldsChanged: "CUSTOM_FIELDS_CHANGED_EVENT",
        // A Watch folder was added, changed or removed, here or as the status feed reports; `detail.message`, if any,
        // says what
        watchFoldersChanged: "WATCH_FOLDERS_CHANGED_EVENT",
        // An External folder was added, changed, scanned, deleted or restored, or an Admin decided on its Removal hold.
        // `detail.message` says what, `detail.assetsLeft` that assets left the Library with it, `detail.assetsCame` that assets
        // came back with it, and `detail.kept`, where a removal left files on hold, how many
        externalFoldersChanged: "EXTERNAL_FOLDERS_CHANGED_EVENT",
        // The account changed its own password; the session carries on with the new token
        passwordChanged: "PASSWORD_CHANGED_EVENT",
        // The account changed its keyboard shortcuts; `detail.message` says how, `detail.shortcut` names the one changed,
        // none for Reset all
        shortcutsChanged: "SHORTCUTS_CHANGED_EVENT",
        // The Dock side changed, by a pick or the viewport's orientation; `detail.side` is the new one
        dockSideChanged: "DOCK_SIDE_CHANGED_EVENT",
        // `detail.theme` is the theme now shown
        themeChanged: "THEME_CHANGED_EVENT",
        // The batch ops' Curate: opens Curation on the picked assets unless they exceed the button's `data-max-selection`
        batchCurateRequested: "BATCH_CURATE_REQUESTED_EVENT",
        // Opens Curation: the queue with no detail, one Sequence with `detail.sequenceId`, picked assets with
        // `detail.assetIds`. The Detail panel's row adds `detail.resumeDetail`, Asset detail's asset and cell, where it
        // comes back when Curation closes
        curateRequested: "CURATE_REQUESTED_EVENT",
        // Triage's "Move … out of Triage" button: sorts the picked assets, or with none picked asks to confirm the
        // sort of everything the search matches but the Exclusions
        sortOutOfTriageRequested: "SORT_OUT_OF_TRIAGE_REQUESTED_EVENT",
        // A Batch op confirmed in the shared dialog (`htmx/batch_confirm_dialog`) was carried out; `detail.op` names it
        // (`Const.batchOps`) and `detail.name` its folder, album or Location (none for the root folder), and `detail.targetId` is
        // the ID of a move's folder, the root folder's too. The server adds how many assets it took (`detail.taken`), how many it
        // left in the Trash as duplicates (`detail.duplicates`), how many External ones it left
        // (`detail.external`), of a move, what its folder is called by then, and the ID of the change's Undo, if it has one
        // (`detail.undo`). What the op was of is `detail.search`, or for a purge, a restore, a date shift or a change of fields
        // of picked assets their `detail.assetIds`. A date shift's own dialog announces it too, with its amount in words
        // (`detail.shift`), and so does that of a change of fields, with the names of the fields (`detail.fieldNames`). The dialogs a folder, an album or
        // a Location is chosen in announce events of their own (`assetsMovedToFolder`, `assetsAddedToAlbum`,
        // `assetsAddedToLocation`)
        batchOpDone: "BATCH_OP_DONE_EVENT",
        // A change in Curation was saved; the counts refresh
        curationChanged: "CURATION_CHANGED_EVENT",
        // Curation closed; `detail.recycledIds` and `detail.clearedSequenceIds` are what it leaves changed, and
        // `detail.searchesAgain` that the grid cannot tell from them
        curationClosed: "CURATION_CLOSED_EVENT",
        // A write that was out as Curation closed has settled, saved or not, or the snackbar's Undo has: the grid
        // searches again
        curationWriteSettled: "CURATION_WRITE_SETTLED_EVENT",
    },

    /**
     * The `data-*` attributes JS reads identity and state from. Templates and the client-side tree and
     * list renderers write the same names; `dataset` reads them camel-cased.
     */
    attributes: {
        expanded: "data-expanded",
        viewedScope: "data-viewed-scope",
        // On a folder tree node or a Location list node of a Triaged folder or a Triaged Location, Categories included:
        // its list's stylesheet colors the row's icon with Triage's accent
        isTriaged: "data-is-triaged",
        // On the name in the row of an External folder's top folder: what it is doing, in the words its stylesheet writes after
        // the name ("on hold"); absent while it is available
        externalState: "data-external-state",
        // On an image of the Library that did not load, which its stylesheet shows as a grey tile (`common/failed-images.js`)
        imageFailed: "data-app-image-failed",
        // On a stage pane's lens: the Loupe's level ("200%"), which its stylesheet shows
        loupeLevel: "data-level",
        isRoot: "data-is-root",
        numOfChildren: "data-num-of-children",
        // On a folder tree node other than the root's: the assets in the folder and in those below it, as
        // the tree last counted them
        numOfAssets: "data-num-of-assets",
        parentFolderId: "data-parent-folder-id",
        folderId: "data-folder-id",
        albumId: "data-album-id",
        // On a value's row in the Fields tab: its Preset's ID, or `true` or `false`
        valueId: "data-value-id",
        fieldColor: "data-field-color",
        locationId: "data-location-id",
        categoryId: "data-category-id",
        kind: "data-kind",
        assetId: "data-asset-id",
        // On a grid cell of an External asset, which a Batch op leaves where it is and whose path has the External folder's icon
        isExternal: "data-is-external",
        // On such a cell while the asset's own file is gone, which slashes the eye of its path (`search-results/folder-paths.js`)
        isOriginalGone: "data-is-original-gone",
        // On such a cell's image: the key of the original's content, which the URL of its Preview carries
        // (`common/content-urls.js`)
        contentKey: "data-content-key",
        dataSrc: "data-src",
        personId: "data-person-id",
        faceId: "data-face-id",
        // On a Change combobox option in its Suggested group: a Person among the nearest
        suggested: "data-suggested",
        // On a Detail panel People row: the Person's name, Hidden state, whether named and asset count (the last two
        // read by the Change combobox, also on its options), and a Video Face's Frame time, for the Face highlights
        personName: "data-person-name",
        personHidden: "data-person-hidden",
        personNamed: "data-person-named",
        personAssetCount: "data-person-asset-count",
        frameTimeMs: "data-frame-time-ms",
        // On a Curation rail frame (`data-asset-id` finds the grid cells beneath): its file name, the stage tag's
        // problems, its Bundle, and whether it is in an album or Location
        frameId: "data-frame-id",
        fileName: "data-file-name",
        problems: "data-problems",
        bundleKind: "data-bundle-kind",
        inAlbumOrLocation: "data-in-album-or-location",
        // On a group header's Curate: the Sequence it opens
        sequenceId: "data-app-sequence-id",
        // On the Detail panel's Curation link: the Sequence it opens over Asset detail
        curateSequence: "data-app-curate-sequence",
        // On a Curation control that runs a write: a double click's later clicks are dropped, wherever they land
        // (`dropRepeatedClick`)
        clickOnce: "data-app-click-once",
        // On a row of Curation's Sequence rail; not `data-app-sequence-id`, which finds a group header's Curate
        railSequenceId: "data-rail-sequence-id",
        // On a group header's Curate: the fewest frames it stays for (`Const.Curation.MIN_FRAMES`)
        minFrames: "data-min-frames",
        // On the batch ops' Curate: the most images it opens Curation on (`Const.Curation.MAX_SELECTION`)
        maxSelection: "data-max-selection",
        // A Curation set's opening frames
        openingPinnedId: "data-opening-pinned-id",
        openingFocusedId: "data-opening-focused-id",
        // On a Curation set's root and the Asset detail fragment, for the Clipping blink: the gray levels a pixel
        // counts as blown or crushed at, and the box the image is fitted into before it is measured
        clippedLevel: "data-clipped-level",
        crushedLevel: "data-crushed-level",
        measurementBox: "data-measurement-box",
        // On a rail item, for the stage's Histogram strip, as the import measured the frame: the Histogram (a byte
        // per bin, Base64) and the fractions crushed and blown; absent on a frame not measured
        histogram: "data-histogram",
        crushedShadows: "data-crushed-shadows",
        clippedHighlights: "data-clipped-highlights",
        // The face strip's column of a frame, and a crop's box in upright pixels: x, y, width, height
        columnFrameId: "data-column-frame-id",
        faceBox: "data-face-box",
        // On a Setting's row: the value its reset button fills in; on Library overrides, also the value it was saved
        // with, whether the Library overrides it, and whether the reset button was pressed since the field was edited
        settingDefault: "data-setting-default",
        settingSaved: "data-setting-saved",
        settingOverridden: "data-setting-overridden",
        settingReverted: "data-setting-reverted",
        // A pick of the explorer's Dock side, and of the Detail panel's (its own, since both docks listen on the body)
        dockSide: "data-app-dock-side",
        detailDockSide: "data-app-detail-dock-side",
        // At the foot of the Detail panel, on an asset in a Stack: the toggle of whether a step goes through the members of
        // Stacks, with the help under it
        stackMembers: "data-app-stack-members",
        stackMembersToggle: "data-app-stack-members-toggle",
        // In the Detail panel's Stack row: each action, by name, and the thumbnail of the primary
        stackAction: "data-app-stack-action",
        stackPrimary: "data-app-stack-primary",
        // Asset detail toolbar's toggles: the Detail panel, the Face highlights and fullscreen
        detailPanelToggle: "data-app-detail-panel-toggle",
        faceHighlightsToggle: "data-app-face-highlights-toggle",
        fullscreenToggle: "data-app-fullscreen-toggle",
        fullscreenKey: "data-app-fullscreen-key", // the key legend's fullscreen entry, gone where the toggle is
        // Shown on an edited asset alone: Show original's toolbar toggle, the title's badge saying whether the stage
        // shows the Edit or the original, and the key legend's `\` entry
        showOriginalToggle: "data-app-show-original-toggle",
        editBadge: "data-app-edit-badge",
        showOriginalKey: "data-app-show-original-key",
        // The Edit panel's toggle in Asset detail's toolbar, for a holder of Edit images
        editPanelToggle: "data-app-edit-panel-toggle",
        // On the stage's canvas while it draws the identity behind the original's color-managed <img>, for the Edit
        // panel's reads; the stylesheet hides it
        editCanvasBehind: "data-app-edit-canvas-behind",
        // On the Asset detail fragment while the Edit panel, and its Crop tool, are open; the grid and stage lay out
        // by them
        editPanelOpen: "data-app-edit-panel-open",
        cropToolOpen: "data-app-crop-tool-open",
        // The stage's bar of held changes: the Crop tool's guide button, the guide's name and the crop's size, Cancel,
        // Done and the count of changes held
        cropGuide: "data-app-crop-guide",
        cropGuideName: "data-app-crop-guide-name",
        cropSize: "data-app-crop-size",
        editCancel: "data-app-edit-cancel",
        editDone: "data-app-edit-done",
        editHeldCount: "data-app-edit-held-count",
        // Asset detail's warning of what is not saved: a choice's button, valued `save`, `discard` or `stay`, and the message
        detailLeave: "data-app-detail-leave",
        detailLeaveMessage: "data-app-detail-leave-message",
        // A People row's button that selects its Face, and under a selected row Change (opens the combobox) and Remove,
        // which carries the label its first click switches to
        faceRow: "data-app-face-row",
        faceChange: "data-app-face-change",
        faceRemove: "data-app-face-remove",
        faceRemoveLastLabel: "data-app-face-remove-label-last",
        // On the People section's root: read-only in the trash; after a correction the snackbar message, a deleted
        // Person's ID and the line that says so, and after a merge the merged Person's ID and the one they merged into
        readOnly: "data-app-read-only",
        resultMessage: "data-app-result-message",
        deletedPersonId: "data-app-deleted-person-id",
        deletedPersonMessage: "data-app-deleted-person-message",
        mergedPersonId: "data-app-merged-person-id",
        mergedIntoId: "data-app-merged-into-id",
        // The Fields section: on its root the routes that change a value and clear a field, and its status line; on a field, and in the explorer's Fields tab too, its
        // ID, its name, its kind (what it is typed in or picked from) and whether something typed is not saved; in it a
        // button's value and the parts that an answer replaces
        valueUrl: "data-app-value-url",
        valuesUrl: "data-app-values-url",
        customFieldsStatus: "data-app-custom-fields-status",
        customFieldId: "data-app-custom-field-id",
        customFieldName: "data-app-custom-field-name",
        customFieldKind: "data-app-custom-field-kind",
        customFieldTyped: "data-app-custom-field-typed",
        customFieldValue: "data-app-custom-field-value",
        customFieldPart: "data-app-custom-field-part",
        // The Detail panel's dimensions row, filled from the shown element's size
        detailDimensions: "data-app-detail-dimensions",
        // On the Asset detail fragment while the Detail panel is open (the grid lays out by it), and the asset the
        // panel and its People section show; not `data-asset-id`, which finds grid cells
        detailPanelOpen: "data-app-detail-panel-open",
        appAssetId: "data-app-asset-id",
        // On the advanced search panel's host in the nav: the route its form loads from
        panelUrl: "data-panel-url",
        // On the same host for a member, absent for a Guest: the account sees triaged items (`context.seesTriaged`)
        seesTriaged: "data-app-sees-triaged",
        // On a combobox field of the panel: its options' route and the form inputs sent with it, whether it takes
        // several names, whether a pick submits its form in place of making a chip, whether Enter then also submits text that
        // is no option, the most it takes and the line shown at that limit
        optionsUrl: "data-options-url",
        optionsParams: "data-options-params",
        multiple: "data-multiple",
        submitsPicks: "data-submits-picks",
        takesText: "data-takes-text",
        maxChosen: "data-max-chosen",
        maxChosenMessage: "data-max-chosen-message",
        // On an option of such a field and a chosen one's chip: the ID a search takes, the chip's label, the element
        // showing the name, and a Person's cover Face, which a new chip copies
        optionId: "data-option-id",
        optionLabel: "data-option-label",
        optionName: "data-option-name",
        optionCover: "data-option-cover",
        // A chosen filter's chip remove button, in the panel and in a filtered search's results title
        chipRemove: "data-chip-remove",
        // A chip of a filtered search's results title, carrying its parameters as `data-app-filter-<param>`; and the
        // title's Edit, which opens the panel
        filter: "data-app-filter",
        editFilters: "data-app-edit-filters",
        // The nav filter button's badge: the number of filters in force, or in the open panel's form
        filterCount: "data-app-filter-count",
        // The Import history: an Import's entry, the `<details>` of its files, the route of the view a part shows (by
        // which the page reads it again), and on a control the route of the view it asks for instead
        importId: "data-import-id",
        importFiles: "data-app-import-files",
        viewUrl: "data-app-view-url",
        view: "data-app-view",
    },

    // Between the names of a path: a folder's under those above it, a Location's under its Category (`NamedPath.SEPARATOR`)
    pathSeparator: " › ",

    context: {
        repoId: "REPO_ID",
        gridMetadataFields: "GRID_METADATA_FIELDS",
    },

    state: {
        selectedAssets: "selectedAssets",
        currentView: "currentView",
        resultsTotal: "resultsTotal",
        searchParams: "searchParams",
        imageDetailLoading: "imageDetailLoading",
        modal: "modal",
        snackbar: "snackbar",
        sequencesToCurate: "sequencesToCurate",
        backgroundTasks: "backgroundTasks",
    },

    localStore: {
        // The grid's metadata fields shown, a JSON array of names; never the TODO row's, which is on until turned off
        gridMetadataFields: "gridMetadataFields",
        // "true" once the "Triage To-dos" switch is turned off; absent while it is on, as it is with nothing kept
        hideTriageTodos: "hideTriageTodos",
        // The explorer's Dock side, once picked, and its share of each axis; `explorer-dock-boot.js` names the same key
        // in its `data-key`
        explorerDock: "explorerDock",
        // The results layout last chosen (`grid` / `map`), seeded into the search parameters on load
        resultsLayout: "resultsLayout",
        // Whether Browse shows triaged items, "true" or "false", as last flipped; seeded into the search parameters on
        // load for an account that sees them, and shown when nothing is kept. A tab whose first URL named the filter
        // keeps that one instead (`sessionStore.showTriaged`)
        showTriaged: "showTriaged",
        // The theme last chosen (`light` / `dark`); the boot script of `includes/header_common` names the same key in
        // its `data-key`
        theme: "theme",
        // The design tweaks panel's state; the boot script of `includes/header_common` names the same key in its
        // `data-key`
        designTweaks: "designTweaks",
        // The People tab's state: each pane's People buckets, Split view, and the panes' sizes on each axis
        peopleView: "peopleView",
        // The Loupe's magnification last chosen on Curation's stage
        loupeLevel: "loupeLevel",
        // The Bundle kinds whose details Curation's rail shows, a JSON array
        curationDetails: "curationDetails",
        // Whether Curation's stage shows the Histogram strips, "true" or "false"
        curationHistogram: "curationHistogram",
        // Whether Curation shows the Sequence rail on the queue, "true" or "false"
        curationSequenceRail: "curationSequenceRail",
        // Asset detail's view: the Detail panel's open state, Face highlights and dock, the Edit panel's open state
        // (`editOpen`) and dock (`editDock`), and whether a step goes through the members of a Stack (`showStackMembers`)
        assetDetailView: "assetDetailView",
        // The Recent destinations: under each Library's ID, the IDs of the folders last moved into, most recent first
        recentDestinations: "recentDestinations",
        // The Custom fields closed in the Fields tab: under each Library's ID, their IDs
        closedFields: "closedFields",
    },

    sessionStore: {
        // The map view last looked at per search scope
        mapViews: "mapViews",
        // The tab's own triage filter, "true" or "false", from the URL of its first page (Triage's "Show all results"
        // tab); "browser" once the tab follows `localStore.showTriaged`. Absent until the tab's first page is seeded
        showTriaged: "showTriaged",
    },

    search: {
        layout: {
            grid: "grid",
            map: "map",
        },
        // The Triage subsets (`TriageSubset.apiValue`), one per Triage to-do in their order, sent as the `subset` parameter
        subsets: {
            noFolder: "noFolder",
            noLocation: "noLocation",
            unknownPeople: "unknownPeople",
            noDateTaken: "noDateTaken",
        },
        // How several people of one search combine (`PeopleMatch.apiValue`), sent as `peopleMatch`; the server defaults
        // to all
        peopleMatch: {
            all: "all",
            any: "any",
        },
        // Sort by match quality (`Const.Search.SORT_RELEVANCE`), which the server refuses without Search text
        sortRelevance: "relevance",
        // Sort by likeness to a description (`Const.Search.SORT_SIMILARITY`), which the server refuses without one
        sortSimilarity: "similarity",
        // The largest page size the server serves (`Const.Search.MAX_RPP`)
        maxRpp: 500,
        // The most people, and the most Locations, one search names (`SearchRequestParser.MAX_IDS`)
        maxIds: 10,
        // The longest Describe search description (`Const.Search.MAX_DESCRIPTION_LENGTH`), counted trimmed
        maxDescriptionLength: 300,
        // The most assets one request for rows of cells names (`Const.Search.MAX_ROW_ASSETS`)
        get maxRowAssets() {
            return this.maxRpp
        },
    },

    // The Batch ops a dialog confirms, as the request for it and its success detail name them: their server
    // `BatchOp.apiValue`
    batchOps: {
        move: "move",
        recycle: "recycle",
        restore: "restore",
        purge: "purge",
        removeFromAlbum: "removeFromAlbum",
        removeFromLocation: "removeFromLocation",
        addToAlbum: "addToAlbum",
        addToLocation: "addToLocation",
        sort: "sort",
        shiftDate: "shiftDate",
        editFields: "editFields",
        export: "export",
    },

    http: {
        // JSON the server adds to a dialog operation's success detail (`Api.Field.SUCCESS_DETAIL_HEADER`)
        successDetailHeader: "App-Success-Detail",
        // On a search's 404, the parameter that names a folder, an album or a Location no longer in the Library, so that the
        // page can search again without it (`Api.Field.NOT_FOUND_HEADER`, `search-results/not-found.js`)
        notFoundHeader: "App-Not-Found",
        // How long a request something waits on gives up after: Curation's reads and writes, the Sequences to curate
        // count, the rows of cells, a save in Asset detail's Fields. One that never answers (a dropped connection, a proxy)
        // then fails, so nothing waits on it for good. Curation's writes count on it outlasting the server's write limit
        // (`curation-writes.js`)
        requestTimeoutMs: 60_000,
    },

    people: {
        // A Person's name length limits (`Api.Constraints.MIN_NAME_LENGTH`, `MAX_NAME_LENGTH`); the Change combobox
        // offers to create a name only within them
        nameLength: {
            min: 2,
            max: 80,
        },
        // The server's `Const.PeopleBucket` names, sent as the `buckets` parameter
        buckets: {
            matched: "matched",
            hidden: "hidden",
            unmatched: "unmatched",
        },
        // The People tab's Main pane and Split view's Duplicate pane, as `data-app-people-pane` and the server's
        // `Const.PeoplePane` name them (a pane list's `pane` parameter)
        panes: {
            main: "main",
            duplicate: "duplicate",
        },
    },
}

window.Const = Const
