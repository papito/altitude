# Altitude

Altitude organizes and searches a library of media assets.

## Language

**Library**:
A collection of assets kept apart from every other: its own folders, albums,
People, Locations, Triage and Trash. Nothing crosses between Libraries, and the
user works in one at a time. It belongs to the server, not to an account: an
Admin, or an account allowed to create Libraries, creates it, and its name is
unique on the server, whatever its case or spacing.
_Avoid_: Repository, Repo, Catalog, Collection in user-facing text.

**Feature**:
One of Triage, Folders, Albums, Locations and People, which a Library can be
without.
The New library dialog asks which ones the Library has; the first Library, made
in Setup, follows the Defaults. An Admin turns one off or on later, for one
Library or by the Default. One that is off is nowhere in the app and keeps what
it holds, but for Triage: turning it off sorts everything in it.
_Avoid_: Module, Option, Capability, Permission (what an account may do).

**Storage**:
Where a Library keeps its originals, Previews, edited images and face images:
This server, or an Object store. It is chosen when the Library is created and
does not change. An External asset's original is not in it: only what the app
derives from it is.
_Avoid_: Backend, Store, File store, Storage location in user-facing text.

**This server**:
The Storage of a Library whose files are in the Data directory, on the server's
own disk.
_Avoid_: Local, Disk, File system.

**Object store**:
A bucket on Amazon S3 or a compatible service that the server's operator has set
up and named in the config file, for Libraries to keep their files in. People
see its name. Only an Admin is told the bucket's name.
_Avoid_: Bucket for the Object store itself (a People bucket is something else),
S3, Cloud storage, Remote storage.

**Reachable**:
The state of a Library whose files can be used. A Library on This server always
is.
_Avoid_: Available (an External folder's state), Online, Connected.

**Unreachable**:
The state of a Library whose Object store does not answer, refuses the server,
or is not the one that has the Library's files, or whose files another server
uses. Its names, folders and searches still work, but no file in its Storage can
be shown, added or deleted, and nothing can be exported, until it is Reachable
again. Nothing is lost.
_Avoid_: Unavailable (an External folder's state), Offline, Blocked, Down.

**Data directory**:
The one directory on the server that holds its database, the files of every
Library kept on This server, and the files of uploads not yet imported. A
backup of the server must cover it, and the bucket of each Object store. An
External folder's directory is never in it: those files are backed up by
whoever keeps them.
_Avoid_: Data folder, Data dir, App home, Volume.

**Models directory**:
The directory on the server that holds the model files the server reads to find
faces and embed scenes and descriptions. Everything in it can be downloaded
again, so it is never part of a backup.
_Avoid_: Models folder, Model cache, Data directory.

**Backup**:
A copy of the whole server as it was at one moment: every account, Library and
Setting, and every file of the Libraries kept on This server. An Admin can leave
out each Preview that can be made again from an original in the Backup. A Backup
never holds the files of Libraries on Object stores, the originals of External
assets or the model files. It is an Incremental backup or an Archive backup.
_Avoid_: Snapshot, Export, Dump, Library backup (it is never of one Library).

**Incremental backup**:
A Backup that shares its files with the others in the same place, so it copies
only the files that none of them has yet.
_Avoid_: Partial backup, Differential backup (it restores the whole server).

**Archive backup**:
A Backup that is one file holding everything, and needs no other Backup.
_Avoid_: Full backup (every Backup is one), Zip, Export.

**Database copy**:
The part of a Backup that holds the whole database: every account, Library and
Setting, and all that the Libraries know of their assets. It is in the form of
the server's own database engine.
_Avoid_: Metadata (what users add to assets), Dump, Export.

**JSON copy**:
The same data as the Database copy, in JSON. An Admin can include it in a Backup,
for scripts to read and for a Server restore into the other database engine.
_Avoid_: Metadata, Dump, Export.

**Server restore**:
Loading a Backup into an empty server, before that server starts.
_Avoid_: Restore on its own, which brings back assets from the Trash or a
deleted External folder; Import, Recovery.

**Date Taken**:
The date and time an asset was captured, distinct from when it was added to the
library. Its calendar day follows the camera's recorded date and does not change
with the viewer's timezone.
_Avoid_: Date Added, Date Imported when referring to capture time.

**Date Imported**:
The date and time an asset was added to the library, distinct from when it was
captured. Its calendar day is a day in the server's time zone.
_Avoid_: Date Taken when referring to import time.

**Date Updated**:
The date and time an asset itself was last changed: renamed, moved to a folder,
sorted out of Triage, put in the Trash or taken out of it, brought back from
being a Recoverable asset, its Edit rendered, or its values in a Custom field
changed. An asset not changed since has the moment its import completed. Adding
it to an album or a Location or naming a person in it is no change of the asset,
nor is a change of its importer's account, of a Custom field or of a Preset.
_Avoid_: Date Modified, Last edited (an Edit is one change among these).

**Import**:
One delivery of files to a Library, kept as a record: one upload from a browser,
of chosen files or of a whole folder tree, one scan of a Watch folder that
found files, or one scan of an External folder that found new ones. Its files
land in Triage, or skip it: sorted into one chosen folder, or, when the Import
keeps their folder structure, into folders that mirror it, as an External
folder's always are. In a Library with Triage off, those with no folder
chosen land in the root folder. A server can have Import off in its config: then
no Library takes any Imports, and External folders show as paused.
_Avoid_: Batch (a Batch op is the Selection's), Job, Run, Upload when referring
to the record.

**Import file**:
One file of an Import with its outcome: imported, already in the Library,
unsupported, or failed. Until it has one it is pending.
_Avoid_: Entry, Item, Line.

**Watch folder**:
A directory on the server that the app scans for new files and imports into one
Library, including files that arrived while the app was not running. It is not
a folder of the Library, and it may delete the files it has imported and those
the Library already has, but never one whose content only an External asset
holds, which may be the last copy. An Admin sets it up, and owns the assets it
imports.
_Avoid_: Hot folder, Inbox, Drop folder, Monitored folder.

**External folder**:
A top-level folder of the Library that shows a directory on the server as it
is: its files are indexed where they are, and the app never copies, changes or
deletes them. The folders below it mirror the directory's own, each from the
first file indexed in or below it. An Admin sets it up, under a name of its
own, and owns the assets it indexes. Restore, in the External folder history,
brings a deleted one back as it was, with the assets the deletion took, until
its Recovery window ends.
_Avoid_: Live folder, Linked folder, Referenced folder, Read-only folder; Watch
folder, which takes its files into the Library and is no folder of it.

**External asset**:
An asset whose original is a file of an External folder's directory, where it
stays. What the Library itself holds of it can change (its albums, Locations,
people and Edit); it is never moved, moved to Trash or renamed, and
it leaves the Library when its file leaves the directory, though it can come
back with the file until its Recovery window ends (Recoverable asset). It stays
the asset it is when its file is rewritten there (Refresh). A file whose
content the Library already has is no asset: it is already in the Library.
_Avoid_: Linked asset, Referenced asset, Remote asset, Read-only asset.

**Refresh**:
What becomes of an External asset whose file was rewritten in its directory:
what is read off a file is read again, and what the Library itself holds of it
stays. Its people stay too where the file has the same picture still, as with
other tags. A refresh is no Import.
_Avoid_: Reimport, Resync, Reindex.

**Unavailable**:
The state of an External folder whose directory cannot be read: gone, not
listable, or found empty where it had files or has Recoverable assets. Its
assets stay as they are, their originals unavailable, and nothing is removed
until it is back. An original is unavailable too while its own file is gone
and its asset is still there, as on a Removal hold.
_Avoid_: Offline, Missing, Disconnected, Orphaned.

**Removal hold**:
What an External folder is on when a scan finds more of its files gone than it
may remove unasked within 24 hours: more than half of the files it remembers or
of its assets, or as many files as the removal limit, a Setting. Every file it
remembers counts, an asset's or not. So it is when the files gone may be on a
drive that is away, when another drive is in the place of that, when as many
files are other pictures now, or when it cannot be told for a day whether a file
is gone. After an Admin has led it to another directory, one such file is
enough, until that directory has proved to be the right one. Their assets stay
as they are until an Admin has decided or the files are back.
_Avoid_: Pending removal, Needs review, Quarantine.

**Recovery window**:
The days after an External asset is removed from the Library, or an External
folder deleted, in which it can come back: as many as a Setting says, 30 at
the least. Once it has ended, the daily purge purges the asset, but not while
its file may still be there unseen, as before a scan has looked since, while
its External folder is paused, Unavailable, on a Removal hold or on an edited
path not proven yet, or while the drive that had the file is away. The assets
of a deleted External folder are purged by the clock alone. Purge now, in the
External folder history, purges a Recoverable asset at once.
_Avoid_: Grace period, Retention period.

**Recoverable asset**:
An External asset removed from the Library, its file gone or its External
folder deleted, that can still come back: in its Recovery window, or after
that until it is purged. It is in no search, list or count meanwhile, the
Trash's included, and comes back as it was, with its albums, Locations, Faces,
Edit and Preview, where its file is found again anywhere in
its External folder's directory, with the content it had or under the same
name with the same picture. It stays as it is while another asset has that
content, and none comes back where several have that name and picture. One
removed with its External folder comes back with that folder's Restore.
Coming back is no Import.
_Avoid_: Waiting, Parked, Kept (said of files that a scan still remembers),
Soft-deleted, Pending purge.

**Live asset**:
An asset that is neither in the Trash, nor a Recoverable asset, nor being
purged. Only a live asset is in albums and Locations and counts for the people
on it. A cover belongs on a Face on a live asset. A failed reassignment can
leave the old cover in place. No two live assets of a Library have the same
content.
_Avoid_: Active asset, Visible asset.

**External folder history**:
An Admin's record of what became of a Library's External folders and their
files, and why: removals with every file, Removal holds, path edits, pauses,
deletions, Restores, files that came back and purges, each by an Admin, a scan
or the daily purge. It is read in a dialog of its own, opened from an External
folder, that External folder's or the whole Library's, or from the root folder,
the whole Library's; deleted External folders are included in the whole
Library's. No entry is ever changed; one is deleted once older
than a Setting says, never while an asset of it can still come back.
_Avoid_: Audit log (the accounts' log), Activity log; Event (for one of its
entries, each the record of one change).

**Background task**:
One piece of long-running work on the server whose progress the app counts, in
files or in assets: how many are done and, once that is known, of how many. It
has a class (uploads, Watch folders, External folders, purges, Previews,
backups or People), and belongs to one Library or to the server itself. An
account sees its Library's tasks of the classes that its Permissions cover. Only
an Admin sees the server's. The Background tasks are an Import while it is in
progress, the walk of a scan that somebody asked for, any scan's reading of
External folder files that were rewritten or may have been moved, the refresh of
an External folder's assets whose originals were rewritten, a Library's purge
until the last asset handed over for purging is dealt with, the making of a
Library's Previews that a Server restore did not have, the search for the faces
that were missed while People was off, and a backup of the server.
_Avoid_: Job, Run, Batch (a Batch op is the Selection's).

**Migration**:
What brings a server's database and stored files, made by an older version of
Altitude, to what the installed version needs. Altitude is closed until it is
done, and an Admin starts it. To the user it is a database upgrade.
_Avoid_: Update, Conversion, Background task (nothing else runs beside it).

**Migration step**:
One named part of a Migration, done in a fixed order. A finished step is never
done again, and one that was cut off goes on from the work it had saved.
_Avoid_: Task, Phase, Stage, Job.

**Location**:
A user-defined place: a name and a pin (a WGS84 point placed on a map, never
typed), holding pointers to any number of assets, optionally under a Category.
_Avoid_: Place, Geotag, Pin when referring to the entity rather than its point.

**Category**:
A named container for Locations, one level deep, with no pin and no assets of
its own. Locations and Categories share one name pool per Library.
_Avoid_: Parent, Folder, Group.

**Custom field**:
A named property that a Library defines for its assets, of one type: keyword,
text, date, number (whole or with a fraction), boolean or URL. An asset can have
one value in it, or several if the field allows it, and the field can have a
color that sets it apart from the others.
_Avoid_: Metadata field (a row under a grid cell), Attribute, Property, Tag.

**Preset**:
One of the values that a Custom field offers. A Custom field with Presets takes
no other value, so a new value becomes a Preset first.
_Avoid_: Option, Choice, Suggestion, Default, Predefined value.

**Field value**:
One value that an asset has in a Custom field: a Preset, or a value of its own.
_Avoid_: Tag, Metadata value.

**Name key**:
The folded form of a name under which two names are the same name: names that
differ only in letter case, in any script ("Weiß" and "WEISS"), or in how their
characters are encoded (a combining accent, a full-width letter, a ligature)
share one, while names that differ in an accent ("Émile" and "Emile") do not.
Libraries, folders among their siblings, albums, Locations and Categories,
Custom fields, and People are unique under their names' keys. The key is never
shown: a name is shown with its own case and letters.
_Avoid_: Lowercase name, Case-insensitive name, Normalized name (the name as
stored).

**Choice menu**:
A control that picks one of several values from a popover list, such as the
results grid's Group and Sort, the nav's Library menu, opened by the current
Library's name beside Browse, or its Settings menu of the settings pages; its
trigger shows the current choice.
_Avoid_: Dropdown, Select (a select is a form's field).

**Pin**:
The point of a Location, placed by clicking a map or from a place-name search.
_Avoid_: Coordinates, Lat/Long in user-facing text.

**Plotted point**:
Where the map draws an asset of a search: at the asset's own GPS position, or,
when it has none, at the Pin of each Location it is in. Counts on the map count
plotted points, so an asset without a position in two Locations counts twice.
_Avoid_: Marker, Geotag.

**Map area**:
A rectangle of the map that narrows a search to the assets plotted inside it.
A Crowded pin opens one, and "Show only these in the grid" keeps it.
_Avoid_: Bounding box, bbox in user-facing text.

**Crowded pin**:
A map pin standing for several Plotted points, shown as a representative
thumbnail with a count. It zooms in until its points separate, and opens their
Map area when they cannot.
_Avoid_: Cluster in user-facing text.

**Date Group**:
The assets in a search result whose selected date, either Date Taken or Date
Imported, falls on the same calendar day.

**Video**:
An asset whose media type is video: a stored original with a duration, one
Preview, and Faces each pinned to a Frame time.
_Avoid_: Movie, Clip, Film.

**Preview**:
The small still image standing for an asset in the grid and on the map. For a
Video it is one of its Sampled frames. An edited asset's Preview shows its Edit,
except in Curation, which shows the original's.
_Avoid_: Thumbnail, Poster.

**Sampled frame**:
One of the evenly spaced frames of a Video from which its Faces and its Preview
are chosen.
_Avoid_: Keyframe.

**Frame time**:
The moment within a Video, measured from its start, that a Face or the Preview
was taken from.
_Avoid_: Timestamp, Offset, Position.

**Face quality**:
How recognizable a detected face is: the norm of its raw embedding, higher is
better. It drops with blur and occlusion and decides the face's tier.
_Avoid_: Confidence, Score (the detector's), Sharpness.

**Enrolled face**:
A Face whose quality clears the enroll threshold: it may start a new Person and
is a candidate when other faces are matched.
_Avoid_: Good face, Reference face.

**Match-only face**:
A Face of lesser quality, or seen in too few Sampled frames of a Video: it may
join a known Person but never starts one, is never a match candidate, and is
dropped when it matches nobody.
_Avoid_: Weak face, Low-quality face in user-facing text.

**Matched person**:
A Person the library treats as established: a Face on at least three assets
outside the trash, or named. Not about face matching: a Matched person is one
whose faces have accumulated.
_Avoid_: Verified, Complete, Above threshold.

**Unmatched person**:
A Person with a Face on fewer than three assets outside the trash and no name:
a merge candidate or noise.
_Avoid_: Unverified, Incomplete, Below threshold.

**Unknown person**:
A Person with no name that is neither hidden nor discarded, whatever its
bucket: an Unmatched person, or a Matched one whose faces made it established.
_Avoid_: Unnamed person, Stranger, Unidentified.

**Merge suggestion**:
A Person whose average face is close enough to the viewed Person's that they
may be the same. The panel under the Results title offers one at a time, to
merge or to keep as different.
_Avoid_: Duplicate, Candidate.

**Hidden person**:
A Person taken off the People list by the user; its Faces still match. Being
hidden overrides the tier: a hidden person is neither Matched nor Unmatched in
the list.
_Avoid_: Suppressed, Invisible, Archived.

**People bucket**:
One of Matched, Unmatched or Hidden; every listed Person is in exactly one. The
People tab shows the union of the buckets switched on, Matched alone by default.
_Avoid_: Type filter, Quality category, Tier (a Face has a tier, a Person a
bucket).

**Split view**:
The People tab divided into two panes, each with its own People buckets, so a
person in one pane can be dragged onto a person in the other. The panes stack
when the Dock side is left or right and sit side by side when it is top or
bottom.
_Avoid_: Dual pane, Clone, Mirror.

**Main pane**:
The People tab's first pane, always shown, which carries the Split view switch.
_Avoid_: Top pane, Left pane, Primary pane.

**Duplicate pane**:
The People tab's second pane, shown only in Split view, with People buckets of
its own.
_Avoid_: Bottom pane, Right pane, Secondary pane, Clone.

**Results title**:
The block above the results toolbar naming what the results are scoped to: a
Person, a folder's path, an album, a Location, a Triage subset (the assets one
of the Triage summary's counts shows) or the Search text, with the way back to
the results without that scope. A Filtered search's is "Search results" over
its Search filters.
_Avoid_: Header, Banner, Scope bar.

**Selection**:
The assets a Batch op acts on, in one of two forms: the assets picked in the
grid, or, after Select all, everything the results hold, shown in the grid or
not, but its Exclusions. A new search clears it. A Batch op on a Stack's primary
takes the assets that it hides too.
_Avoid_: Batch as a noun for the assets (the op is a Batch op), Result set,
Marked, Checked.

**Select all**:
The act, and the button beside the results' total, that makes the Selection
everything the results hold. Unpicking an asset afterwards ends it: the
Selection is then the assets shown in the grid, without that one and without
the Exclusions. A Describe search's results have none: they are selected as
picked assets alone.
_Avoid_: Select everything, Check all, Mark all.

**Exclusion**:
An asset taken out of the Selection after Select all without ending it, by a
Shift+Ctrl+click on its Preview in the grid (Shift+Cmd+click on a Mac), which
then shows a minus where the check was, or by a box dragged over several with
the same keys. The same click, a plain click on the minus, or a box dragged
with Shift alone puts it back. A Batch op leaves every excluded asset as it
is.
Picked assets have none: there an asset is unpicked.
_Avoid_: Deselected, Skipped, Unchecked, Omitted.

**Batch op**:
An operation on the Selection: Move, Move to Trash, Add to album, Remove from album,
Add to location, Remove from location, Date shift, Edit fields and Export; in Triage, Sort and
Curate Selected too; in the Trash, Purge and Restore. Stack and Unstack are Batch
ops of picked assets alone. After Select all every Batch op is
confirmed first, by a dialog that says how many assets it takes, and Curate
Selected is not offered; on picked assets only Purge and Restore, the Trash's
own, are confirmed, though another may open a dialog to choose its target,
amount, values or format. A Move or a Move to Trash leaves the Selection's External assets
as they are, and says how many.
_Avoid_: Bulk action, Mass action, Batch alone.

**Undo**:
The button on the message that reports a change to the Library, which takes the
change back. It puts back only what is still as the change left it, and says how
much it left. Only the account that made the change is offered it, for as long as
the message lasts. The Edit panel and Curation each have an Undo of their own.
_Avoid_: Revert (an Edit's), Restore (from the Trash), Rollback.

**Move**:
Putting an asset in a folder, which takes it out of the one it was in. Nothing
else is a Move: an asset is added to an album or to a Location, and stays in
its folder. An External asset is never moved, and nothing is moved into an
External folder.
_Avoid_: Move for an add to an album or a Location; File, Transfer.

**Move to menu**:
The Batch ops' menu of the places the Selection can go, opened by the button
that reads "Move to…": Folder, Location and Album. Folder starts a Move,
Location an Add to location and Album an Add to album. Its name is the menu's
alone: the dialogs its Location and Album open, and the messages after them,
say "add".
_Avoid_: Move button, Destination menu, Add menu.

**Date shift**:
Moving the Date Taken of every asset of the Selection by the same amount, for
example to correct a camera's wrong clock. In the Tools menu it is Shift Created
Date. It changes only the Library, never an original file, and leaves an asset
with no Date Taken as it is. An External asset keeps its shifted date when its file is rewritten.
_Avoid_: Date change, Time adjustment.

**Export**:
A copy of assets downloaded to the user's computer: the Selection, or a folder
with every folder below it, the root folder's being the whole Library. A
folder's takes triaged assets only where the page lists them, and in Triage no
others. It is of Export files, all together, or an Export tree, which mirrors
the Library's folders, with the assets of the root folder in one named "root".
An edited asset is exported with its Edit, any other as its original. It
changes nothing in the Library, needs no Permission, and takes nothing from the
Trash.
_Avoid_: Backup, Save, Download alone (the dialog's button).

**Recent destination**:
A folder assets were last moved into from this browser, listed in the dialog
where a Move's folder is chosen. Each Library has its own, and the server keeps
none.
_Avoid_: Recent folder, Last folder, Favorite.

**Search text**:
What the user types into the nav's quick search input, or the Advanced search's
field for it, which holds the same text: Search terms, optionally joined by
`OR`, excluded with a leading `-`, or quoted into a phrase. Typed into the
quick search it searches the view it is typed in: Browse, with the triaged
assets while they are shown, or Triage, the triaged assets alone; never the
trash. In an Advanced search it searches what Search in picks, as much of it
as the other Search filters leave. The Advanced search labels its field Keywords, and
the Search text's chip in a Filtered search's Results title names its remove
control with that word; it is a label of those two and no term: the term is
Search text.
_Avoid_: Query, Search string in user-facing text.

**Advanced search**:
The panel under the nav's quick search that combines Search filters into one
search, and the search it runs. It opens with Search in, the assets it covers.
Its first field is Describe, which takes a Description; the Search text's
field and the other Search filters follow. It searches those assets, never the
trash, narrowed by every filter at once. A folder's Search here opens it with
that folder chosen.
_Avoid_: Filter panel, Search builder, Query builder in user-facing text.

**Search in**:
The first row of the Advanced search, which picks the assets the search
covers: Library, the sorted assets; Triage, the triaged ones; or All, both. It
opens on what the view shows: in Browse on All while triaged items are shown
and on Library while they are not, in Triage on Triage. A pick lasts for the
search it is made for and is not remembered. The results of Triage are shown
in Triage, and the others in Browse. A Guest, who sees no
triaged asset, has no such row. Library is a label of this row alone: the
term Library stays the whole of it, Triage and Trash included.
_Avoid_: Scope, Search scope, Mode.

**Search filter**:
One thing an Advanced search narrows by: a Description, the Search text, one
folder (with the folders below it), people (all of them, or any of them),
Locations (any of them), a Date Taken range or a Date Imported range of whole
days. Every filter must hold for an asset to match.
_Avoid_: Facet, Criterion, Condition.

**Filtered search**:
A search with a Description, whatever else it holds, a date range, two people
or more, two Locations or more, or more than one of the Search text, a folder,
a person and a Location: one that no single scope names. Its Results title
shows each Search filter as a chip that removes it, the Description's first,
and Edit, which opens the Advanced search on it.
_Avoid_: Advanced search when referring to the results, Combined search, Multi-search.

**Description**:
The words that say what a photo shows ("woman in a park"), written into the
Advanced search's Describe field: at most 300 characters, on one line or
several. It is not matched against names or words, as the Search text is, but
against how the still images look.
_Avoid_: Prompt, Caption, Query, Semantic query.

**Describe search**:
A search with a Description: the still images that look like it among the
assets its other Search filters match. It opens by Similarity, most alike
first, where the filters decide which assets are in it and nothing of their
order, the Search text included. It ends at the Describe match threshold and
the Describe result limit, both Settings, so a narrow filter can leave few
results or none; its Weaker matches come last, under a header of their own.
Sorted otherwise, or grouped, it shows the matches above that header in the
sort's order and grouping, and then the Weaker matches in the same. It is laid
out on the grid, never on the map, in Browse or in Triage, and never searches
the trash. Videos and animated images are never in it.
_Avoid_: Semantic search, AI search, Visual search, Smart search in user-facing text.

**Weaker match**:
A result of a Describe search that looks under a set fraction as much like the
Description as the best match does: the Describe weaker matches Setting, a
fraction of the best match's likeness and no fixed score, since a short
Description scores low throughout. The Weaker matches are the end of the
results, under the header "Weaker matches" with their count; none is hidden.
In a sorted or grouped Describe search they are sorted and grouped apart,
after the other matches, so a day or a Location with matches on both sides of
the header is there twice.
_Avoid_: Poor match, Bad match, Low-confidence result, Irrelevant result; Strong
match for the ones above the header, which have no name.

**Search term**:
One word or one quoted phrase of the Search text. A word matches the start of a
word; a phrase matches whole consecutive words within a single name or value.
_Avoid_: Token, Keyword.

**Search source**:
A kind of name a Search term can match: a Person, a Location, a Category, a
folder on the asset's folder path, an album, a Preset of a keyword or URL field
that the asset has, or the asset's Search document.
_Avoid_: Field, Facet.

**Search document**:
The searchable words kept for one asset itself: those of its file name, then
those of its own keyword, text and URL values. Names of people, Locations,
Categories, folders and albums are not part of it, and neither are Presets.
_Avoid_: Index entry, Search index when referring to one asset's words.

**Relevance**:
How strongly an asset matches the Search text: each Search term counts for the
most important Search source it matched (Person, then Location, Category, then
folder, album or Preset alike, then Search document), and the terms add up. It
orders a search by Search text, never a Describe search, where the Search text
only decides which assets are ranked.
_Avoid_: Rank, Score, Weight in user-facing text.

**Similarity**:
How much a still image looks like a Description. It is the order a Describe
search opens in, most alike first, the first choice of its Sort menu, and the
order within each group of a grouped one; no other search has it.
_Avoid_: Likeness score, Match score, Confidence, Distance in user-facing text.

**Admin**:
The account type that may do everything in every Library. It alone changes
Settings, sets up Watch folders, creates another Admin, and edits, deactivates
or deletes an account.
There can be several; the last active one cannot be removed.
_Avoid_: Owner, Superuser, Root.

**Guest**:
The account type that can only look at the Libraries shared with it, and export
what Browse shows it of them. It never holds a Permission.
_Avoid_: Client, Viewer, Read-only user.

**Permission**:
One thing a User may do in one Library, granted per account and per Library:
Import, Curate own, Curate all, Organize, Edit metadata, Manage metadata, Create
Users, Create Guests, Trash, Purge, Edit images. Looking and exporting need none.
Creating Libraries is allowed per account, not per Library.
_Avoid_: Role, Right, Privilege, Policy.

**Organize**:
The Permission to arrange a Library: move assets into folders (a triaged one
stays in Triage), sort any account's triaged assets, manage folders, albums,
Locations and Categories, and merge or hide People. An upload that skips
Triage needs it as well as Import.
_Avoid_: Add to Catalog, Add to Library, Manage.

**Manage metadata**:
The Permission to define a Library's Custom fields and their Presets. Its holder
can also add a Preset while giving an asset a value.
_Avoid_: Edit metadata (the Permission to change what an asset has).

**Setting**:
A tunable value with a default, changed by an Admin on the Defaults page. It is
a Live or a Restart setting, and either a Server setting (one value for the
whole server, marked "System-wide" in the app) or a Library setting.
_Avoid_: Config, Option, Preference, Parameter, Tunable, Global setting.

**Defaults**:
The settings page of the Settings, an Admin's alone, the first of the nav's
Settings menu.
_Avoid_: Default Configuration, Settings page.

**Default**:
A Library setting's value saved on Defaults, which a Library follows where it
has no Library override. Not the Setting's default, which Reset fills in.
_Avoid_: Inherited value, Global value.

**Library override**:
A Library's own value of a Library setting, set by an Admin on its Library
overrides page, second in the Settings menu. Saving the Default's value
removes it.
_Avoid_: Library setting (a Setting of that scope), Custom value.

**Library statistics**:
The settings page, "Library: Statistics" in the app, that shows every account but
a Guest how many assets the current Library holds and how large their originals
are: by where they are (sorted, in Triage or in the Trash), then by images and
videos, file type, year taken and where the originals are kept.
_Avoid_: Repo stats, Dashboard, Analytics.

**User Preferences**:
The settings page that every account has of its own. It lists the keyboard
shortcuts, and each account changes the keys of most of them for itself.
_Avoid_: Profile, Account settings.

**Live setting**:
A Setting whose new value is used from the next operation that reads it, with
no restart.
_Avoid_: Hot setting, Dynamic setting.

**Restart setting**:
A Setting whose new value is used only after the next server start. Until then
it has both a saved value and a running value.
_Avoid_: Static setting, Boot setting.

**Dock side**:
Where a docked panel sits: left, right, top or bottom. The explorer is docked
to a side of the results, and the Detail panel to a side of Asset detail's
media; each has its own Dock side. The Edit panel has none of its own: it
takes the side opposite the Detail panel's.
_Avoid_: Layout (the results' Grid or Map), Position, Arrangement, Orientation.

**Asset detail**:
The dialog that shows one asset at full size, stepping to the previous or next
asset of the results. While it is open the URL names the asset and whether its
Detail panel is open; opened from that URL it shows over the default results,
with no previous or next.
_Avoid_: Lightbox, Image detail, Viewer.

**Detail panel**:
One of Asset detail's two docked panels, with the Edit panel, holding the
asset's People, its values in Custom fields and its Details.
_Avoid_: Metadata panel, Info panel, Sidebar.

**Face highlight**:
A Face's box drawn on the media, with its Person's name in a badge under it.
_Avoid_: Bounding box, Face box, Tag in user-facing text.

**Edit panel**:
One of Asset detail's two docked panels, in which a user with Edit images
changes a still image's Edit: its sections Crop & rotate, Light, Color and
Effects, with Undo and Redo. It sits on the side opposite the Detail panel.
Every change is held until Done saves them as one change of the Edit, and
Cancel drops them. Closing it, closing Asset detail or stepping to another
asset while a change is not saved yet asks whether to save it, discard it or
keep editing.

**Edit**:
A still image's adjustments, made in the Edit panel. The server keeps one Edit
per asset, the one last saved; the Edit panel's Done saves it. Undo and Redo go
through the Edits made while the Edit panel is open on the asset, and are forgotten
when the panel closes, Asset detail closes or steps to another asset, or a save
finds the Edit changed elsewhere or fails. Revert to original
is a change to an Edit that changes nothing, which Undo takes back while the
panel stays open. The original file is never written. An asset is edited when its
Edit changes a pixel. It is not the Edit button beside a Filtered search's
chips, which opens the Advanced search.
_Avoid_: Recipe, Develop settings, Adjustment layer in user-facing text.

**Effects**:
The Edit panel's section of Sharpen, Clarity, Vignette and Grain.

**Crop tool**:
The Edit panel's tool that shows the whole image on Asset detail's stage under
a crop rectangle to move and resize; a drag outside the rectangle rotates the
image. Opening and closing it saves nothing: what it changes is held with the
panel's other changes until Done or Cancel.

**Level tool**:
The Edit panel's Level (draw line): a line drawn along something level or plumb
sets Straighten so that the line becomes horizontal or vertical, whichever is
nearer. It works over the edited image, or in the Crop tool when that is open.

**Auto-level**:
The Edit panel's button that sets Straighten from the image's own straight
lines, or leaves it as it is when no lines agree.

**Display image**:
The image Asset detail shows of an edited asset in place of its original: its
Edit rendered by the server, at most 3840 px on the long edge. Anyone who may
see the asset sees it, and Show original shows the original instead.
_Avoid_: Rendition, Proxy, Thumbnail.

**Show original**:
How Asset detail shows an edited asset's untouched original, to every viewer,
Guests included: while `\` is held, or from a press of the Show original toggle
until it is pressed again, Asset detail steps to another asset, or the Edit
panel opens or makes a change. Face highlights and the size shown are then the
original's.

**View settings**:
Which details the grid shows under each asset, chosen per browser tab in the
⚙ View popover. They are not Settings.
_Avoid_: Display options, Grid options, View options.

**Browse**:
The view of the sorted library, where the explorer finds assets by folder,
album, Person or Location. It shows the triaged assets beside them, its
explorer lists the Triaged folders and Triaged Locations, and the counts of
its folders and People take the triaged assets in, until "Show triaged items"
is turned off in the ⚙ View popover, a choice each browser remembers. A tab
opened on Browse with triaged items shown, as the Triage-only notice's link
opens it, keeps showing them, whatever the browser remembers, until the
switch is turned in it.
_Avoid_: Browse mode, Repository view in user-facing text.

**Triage**:
The view of imported assets not yet sorted. A triaged asset moved into a
folder stays in Triage; only sorting takes it out, with the button that starts
the row above its results: the picked assets, or with none picked everything
the results hold but the Exclusions. The explorer there manages folders,
Locations and People, the Triaged folders and Triaged Locations among them,
and searches each among the triaged assets alone; one with none in Triage
shows the Empty state. The quick search typed there, and an Advanced search
opened there, search the triaged assets alone. It is a Feature: a Library
with Triage off has nothing in it.
_Avoid_: Triage mode, Inbox, Unsorted.

**Sort**:
To take a triaged asset out of Triage into the sorted Library: nothing but its
Undo puts it back. One in no folder lands in the root folder. The button
reads "Move 12 selected out of Triage" for picked assets, which it sorts on
the click, and otherwise, with nothing selected or after Select all, "Move all
120 out of Triage" ("Move 1 out of Triage" for one, "Move all 10000+ out of
Triage" past the total's cap), and with Exclusions "Move all 120 but 3 out of
Triage": everything the search matches but the Exclusions, shown in the grid
or not, once a dialog that says how many has been confirmed. A Describe
search's results are sorted as picked assets alone. It is not the results'
Sort, the Choice menu that orders them.
_Avoid_: Release, Publish, Approve, File; Move alone, which puts an asset in a
folder and sorts nothing.

**Triaged folder**:
A folder created in Triage that has never held a sorted asset or a folder of
Browse, itself or in a folder below it. Triage lists it, and Browse only while
"Show triaged items" is on, its icon in Triage's accent and, in Browse, its
name followed by "(triage)"; once it holds either it is a folder like any
other. So it is once adopted: a folder added in Browse under its name, beside
it, adds nothing and takes it into Browse, with every folder above it. Only the
Undo of the change that took it into Browse makes it a Triaged folder again,
and only while it holds neither.
_Avoid_: Triage-only folder, Staged folder, Pending folder, Hidden folder.

**Triaged Location**:
A Location created in Triage that has never held a sorted asset, or a Category
created in Triage that has held Triaged Locations alone. It is listed and
marked as a Triaged folder is, and adopted as one is: a Location added in
Browse under a Triaged Location's name, or a Category under a triaged
Category's, takes it into Browse, a Location with its own pin and its
Category. Only an Undo makes it triaged again, on the same terms as a Triaged
folder. Text that names a Category that is one says "Triaged Category".
_Avoid_: Triage-only Location, Staged Location, Hidden Location.

**Triage to-do**:
One of four things a triaged asset lacks before it is sorted: a folder (the
root folder counts as none), a Location, a name for each of its people (it
has an Unknown person), or a Date Taken. Each is named "No folder", "No
Location", "Unknown people" or "No Date Taken", in that order, wherever it is
shown.
_Avoid_: Issue, Problem, Warning, Missing metadata.

**Triage subset**:
The triaged assets with one Triage to-do, opened from its count in the Triage
summary and titled by the to-do's name.
_Avoid_: Filter, Bucket.

**TODO row**:
The first row of a Triage cell's metadata, with no label, holding a badge for
each of the asset's Triage to-dos; an asset with none has no row. The
"Triage To-dos" switch of View settings, on until turned off and offered only
in Triage, shows it.
_Avoid_: Warnings, Issues row, Status.

**Triage summary**:
The sentence above Triage's results, while they are all of Triage, stating
how many assets are in triage and, for each Triage to-do in its order, how
many of them have it; each of those counts above zero shows its Triage
subset.
_Avoid_: Banner, Callout, Tally, Info message.

**Triage-only notice**:
The warning above Triage's results, in the Triage summary's place while they
are narrowed (by a folder, a Person, a Location, a Triage subset, Search text,
the advanced search's filters or a map area), saying they are only the
triaged assets, with a link to the same search in Browse, triaged items shown,
in a new tab, which keeps showing them without changing the remembered choice.
Narrowed results that find nothing on the grid show the Empty state instead,
as they do as soon as everything they held is sorted.
_Avoid_: Banner, Filter warning.

**Empty state**:
What the grid shows when results find nothing, faint, under the icon of what
the results title names, or of the view when nothing is named, a line for
the view, the chip that clears a map area if one is set and, when the same
search finds something with the triaged items in, a link to them. The whole of
Triage shows its Triage summary instead. Neither has a toolbar. The words are
under **Results** in `docs/ui/user-facing-messages.md`.
_Avoid_: Popup, Placeholder, No results message, Triage empty state.

**Sequence**:
Still images in triage, all of one owner's, that the import found shot as one
scene: within a minute of each other by the time of day the camera's clock wrote or, failing
that, by the time in the file name (a date with no time, or the time a file
was last saved, does not count), on the same camera or both naming none,
looking alike by their Scene embeddings, or by their perceptual hashes where
either has none; or, for images with no capture time, looking alike among the
recently imported images of their size.
An image is in at most one Sequence, and a Sequence ends when its last image
leaves triage or is purged. A kept frame leaves its Sequence when the
Curation set resolved holds all of that Sequence's frames still out of the
trash, and a Sequence also ends when its last frame leaves that way.
_Avoid_: Batch (a Batch op is the Selection's), Burst, Stack (which a person makes), Group, Series.

**Stack**:
Assets that a person put together so that the results show one of them, the
**Primary**, for all. They are in one folder, and all in Triage or all out of it.
An asset is in at most one Stack. A Batch op on the primary takes every asset of
the Stack. The Trash shows each asset by itself, and a restore puts the Stack
back together.
_Avoid_: Set (a Curation set is the frames being compared), Group, Burst,
Collection.

**Primary**:
The asset that stands for its Stack in the results. The others are **hidden** by
it, but where a search finds one of them and not the primary: that one is then
shown itself. All of them, the Primary too, are the Stack's **members**.
_Avoid_: Cover (a Person's), Main, Top, Key photo; Child, Duplicate for a hidden
asset.

**Scene embedding**:
A vector a vision model computes over a whole still image, describing its
content and layout. Two Scene embeddings of one model compare by cosine
similarity, 1 for the same picture; embeddings of different models never
compare, even where the two models' vectors are of one length. A frame has one
per Scene model.
_Avoid_: Vector, Feature vector, Image embedding.

**Scene model**:
One of the vision models the import embeds every still image with: DINOv2,
which reads how a picture is laid out, or SigLIP 2, which reads what it shows.
The Sequence rule reads both: two frames alike by either are one Sequence.
_Avoid_: Encoder, Backbone, Vision model.

**Image quality**:
How technically good a still image is, from its sharpness and exposure, on a
scale of 0 to 100. It is about the whole image, where Face quality is about one
face.
_Avoid_: Score, Rating, Quality alone where it could mean Face quality.

**Face sharpness**:
How much fine detail a Face's box holds at a fixed scale. It falls as a face fills
more of the frame, so it compares only between Faces of one Person at a similar
size.
_Avoid_: Face quality (how recognizable a face is).

**Eye openness**:
How far apart a Face's eyelids are, as a fraction of the eye's width, the mean
of both eyes. Lowered eyes read as closed ones do. Eyes differ by person, so it compares
only between Faces of one Person.
_Avoid_: Blink, Eye state.

**Curation**:
The modal where the user keeps the best frames of a Curation set and moves
the rest to Trash. The button that opens it on picked assets, offered in Triage alone,
reads "Curate Selected", and the one that opens it on the queue reads "Curate
all 3 sequences", with the count.
_Avoid_: Culling, Review.

**Curation set**:
The frames being compared: the members of one Sequence still out of the trash,
the first 100 when it has more, or the still images among the assets picked in
Triage's grid.
_Avoid_: Batch (a Batch op is the Selection's), Group.

**Sequence rail**:
The column of Curation listing the Sequences it opened to walk, the one on show
marked and those already dealt with done. Picked assets or a single Sequence
have none.
_Avoid_: Sequence panel, Queue panel, Sidebar.

**Pick**:
A frame the user keeps. A set can have several. Its button reads "Keep" with
the frame's side, and its mark "Keep" with how many others there are.
_Avoid_: Winner, Best.

**Pinned frame**:
The frame held in the stage's left pane to compare the focused frame against.
Pinning keeps nothing: Resolve keeps the Picks, or with none the one frame on
the stage. It has nothing to do with a Location's **Pin**.
_Avoid_: Compared frame, Reference.

**Bundle**:
The frames of a Curation set whose main problem is the same.
_Avoid_: Stack, Group, Batch.

**Contender**:
A frame of a Curation set in no Bundle.
_Avoid_: Candidate (a Sequence's and a face match's word).

**Too close to call**:
A Curation set with no Bundle: the measurements cannot separate its frames.

**Loupe**:
The lens that rides with the pointer over a frame on Curation's stage and shows
the spot under it at the original's pixels, or a multiple of them. L shows it
over the center of the focused frame without the pointer, or hides it again.
Its level is one value for every frame, stepped by the wheel over a pane or by
+ and - (= as +), and kept for the next open. It changes nothing about the
frame.
_Avoid_: Magnifier, Magnifying glass, Zoom (the stage's zoom to a Person's
face).

**Histogram**:
The red, green and blue shapes and the luminance line of an image, with the
fractions of its pixels crushed and blown in its corners. Under a frame on
Curation's stage it is measured at import from the pixels the exposure
measurements read, and shown or hidden by one switch for the stage, kept for
the next open. In the Edit panel it reads the edited image as it is drawn.
_Avoid_: Levels, Tone curve.

**Clipping blink**:
The flashing marks over an image on a stage of its blown highlights and crushed
shadows, at the levels the measurement counts them. The Histogram is its
switch, one for the stage; on Curation's stage it is off when Curation opens
and while the Histogram is hidden. In the Edit panel it reads the edited image
as it is drawn.
_Avoid_: Blinkies, Zebra, Clipping warning, Overexposure mask.
