# Altitude

Altitude organizes and searches a library of media assets.

## Language

**Library**:
A collection of assets kept apart from every other: its own folders, albums,
People, Locations, Triage and Trash. Nothing crosses between Libraries, and the
user works in one at a time. It belongs to the server, not to an account. An Admin
can rename or delete it. A deleted Library is gone from the app at once, and the
server removes its files and records in the background.
_Avoid_: Repository, Repo, Catalog, Collection in user-facing text.

**Theme**:
The colors and shapes of the whole app. One is light and the others are dark. Each
browser remembers the one picked in it, and until then shows Default dark.
_Avoid_: Look, Skin, Appearance, Mode.

**Feature**:
One of Triage, Folders, Albums, Locations and People, which a Library can be
without. One that is off is nowhere in the app and keeps what it holds, but for
Triage: turning it off sorts everything in it.
_Avoid_: Module, Option, Capability, Permission (what an account may do).

**Storage**:
Where a Library keeps its originals, Previews, Camera pictures and face images:
This server, or an Object store. It is chosen when the Library is
created and does not change. An External asset's original is not in it.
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
again.
_Avoid_: Unavailable (an External folder's state), Offline, Blocked, Down.

**Data directory**:
The one directory on the server that holds its database, the files of every
Library kept on This server, and the files of uploads not yet imported. An
External folder's directory is never in it.
_Avoid_: Data folder, Data dir, App home, Volume.

**Models directory**:
The directory on the server that holds the model files, which find faces and
embed scenes and descriptions. Everything in it can be downloaded again, so it
is never part of a backup.
_Avoid_: Models folder, Model cache, Data directory.

**Backup**:
A copy of the whole server as it was at one moment: every account, Library and
Setting, and every file of the Libraries kept on This server. It never holds the
files of Libraries on Object stores, the originals of External assets or the
model files. It is an Incremental backup or an Archive backup.
_Avoid_: Snapshot, Export, Dump, Library backup (it is never of one Library).

**Incremental backup**:
A Backup that shares its files with the others in the same place, so it copies
only the files that none of them has yet.
_Avoid_: Partial backup, Differential backup (it restores the whole server).

**Archive backup**:
A Backup that is one file holding everything, and needs no other Backup.
_Avoid_: Full backup (every Backup is one), Zip, Export.

**Database copy**:
The part of a Backup that holds the whole database, in the form of the server's
own database engine.
_Avoid_: Metadata (what users add to assets), Dump, Export.

**JSON copy**:
The same data as the Database copy, in JSON, which an Admin can include in a
Backup for scripts to read and for a Server restore into the other database
engine.
_Avoid_: Metadata, Dump, Export.

**Server restore**:
Loading a Backup into an empty server, before that server starts.
_Avoid_: Restore on its own, which brings back assets from the Trash or a
deleted External folder; Import, Recovery.

**Date Taken**:
The date an asset was captured and, when known, its time of day. The date follows
the local calendar at capture and does not change with the viewer's timezone.
_Avoid_: Date Added, Date Imported when referring to capture time.

**Date Imported**:
The date and time an asset was added to the library, distinct from when it was
captured. Its calendar day is a day in the server's time zone.
_Avoid_: Date Taken when referring to import time.

**Date Updated**:
The date and time an asset itself was last changed: renamed, moved to a folder,
sorted out of Triage, put in the Trash or taken out of it, brought back from
being a Recoverable asset, its Date Taken set or shifted, its Latest version
changed, or its values in a Custom field changed. An asset not changed since has
the moment its import completed. Adding it to an album or a Location or naming a
person in it is no change of the asset, nor is a change of its importer's
account, of a Version's comment, of a Custom field or of a Preset.
_Avoid_: Date Modified, Last edited (an edit is one change among these).

**Import**:
One delivery of files to a Library, kept as a record: one upload from a browser,
one scan of a Watch folder that found files, or one scan of an External folder
that found new ones. Its files land in Triage, or skip it: sorted into one
chosen folder, or into folders that mirror their own, as an External folder's
always are.
_Avoid_: Batch (a Batch op is the Selection's), Job, Run, Upload when referring
to the record.

**Import file**:
One file of an Import with its outcome: imported, already in the Library,
unsupported, or failed. Until it has one it is pending.
_Avoid_: Entry, Item, Line.

**Watch folder**:
A directory on the server that the app scans for new files and imports into one
Library. It is not a folder of the Library, and it may delete the files it has
imported and those the Library already has, but never one whose content only an
External asset holds, which may be the last copy. An Admin sets it up, and owns
the assets it imports.
_Avoid_: Hot folder, Inbox, Drop folder, Monitored folder.

**External folder**:
A top-level folder of the Library that shows a directory on the server as it is:
its files are indexed where they are, and the app never copies, changes or
deletes them. The folders below it mirror the directory's own, each from the
first file indexed in or below it. An Admin sets it up, and owns the assets it
indexes. Restore, in the External folder history, brings a deleted one back
until its Recovery window ends.
_Avoid_: Live folder, Linked folder, Referenced folder, Read-only folder; Watch
folder, which takes its files into the Library and is no folder of it.

**External asset**:
An asset whose original is a file of an External folder's directory, where it
stays. What the Library itself holds of it can change (its albums, Locations
and people); it is never moved, moved to Trash, renamed or edited. It leaves the
Library when its file leaves the directory, though it can come back (Recoverable
asset), and stays the asset it is when its file is rewritten there (Refresh).
_Avoid_: Linked asset, Referenced asset, Remote asset, Read-only asset.

**Refresh**:
What becomes of an External asset whose file was rewritten in its directory:
what is read off a file is read again, and what the Library itself holds of it
stays, its people only where the file still has the same picture. A refresh is
no Import.
_Avoid_: Reimport, Resync, Reindex.

**Unavailable**:
The state of an External folder whose directory cannot be read: gone, not
listable, or found empty where it had files or has Recoverable assets. Its
assets stay as they are, and nothing is removed until it is back. An original is
unavailable too while its own file is gone and its asset is still there, as on a
Removal hold.
_Avoid_: Offline, Missing, Disconnected, Orphaned.

**Removal hold**:
The state of an External folder when a scan finds more of its files gone, or
with other pictures, than it may act on unasked, or cannot tell whether they are
gone for good, as when a drive may be away. Their assets stay as they are until
an Admin has decided or the files are back.
_Avoid_: Pending removal, Needs review, Quarantine.

**Recovery window**:
The days after an External asset is removed from the Library, or an External
folder deleted, in which it can come back: as many as a Setting says. The daily
purge then purges the asset, but not while its file may still be there unseen.
Purge now, in the External folder history, purges a Recoverable asset at once.
_Avoid_: Grace period, Retention period.

**Recoverable asset**:
An External asset removed from the Library, its file gone or its External folder
deleted, that can still come back: in its Recovery window, or after that until
it is purged. It is in no search, list or count meanwhile, the Trash's included.
It comes back as it was once its file is found again in its External folder's
directory, or with that folder's Restore. Coming back is no Import.
_Avoid_: Waiting, Parked, Kept (said of files that a scan still remembers),
Soft-deleted, Pending purge.

**Live asset**:
An asset that is neither in the Trash, nor a Recoverable asset, nor being
purged. Only a live asset is in albums and Locations and counts for the people
on it, and a Person's cover belongs on a Face on one. No two live assets of a
Library have the same content.
_Avoid_: Active asset, Visible asset.

**External folder history**:
An Admin's record of what became of a Library's External folders, the deleted
ones included, and their files, and why: each change by an Admin, a scan or the
daily purge. No entry is ever changed; one is deleted once older than a Setting
says, never while an asset of it can still come back.
_Avoid_: Audit log (the accounts' log), Activity log; Event (for one of its
entries, each the record of one change).

**Library history**:
The record of who changed what in a Library, and when, with one entry for each
action. An Admin reads all of it on the settings page "Library History", and
every account but a Guest its own entries on "User History". No entry is ever
changed; one is deleted once older than a Setting says. Looking, searching and
exporting are not part of it.
_Avoid_: Audit log (the accounts' log), Activity, Recent changes; Event (for one
of its entries).

**Background task**:
One piece of long-running work on the server whose progress the app counts, in
files or in assets, such as an Import in progress, a Library's purge or a
backup. It has a class and belongs to one Library or to the server itself. An
account sees its Library's tasks of the classes that its Permissions cover. Only
an Admin sees the server's.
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
An asset is in one Location at most.
_Avoid_: Place, Geotag, Pin when referring to the entity rather than its point.

**Category**:
A named container for Locations, one level deep, with no pin and no assets of
its own. Locations and Categories share one name pool per Library.
_Avoid_: Parent, Folder, Group.

**Custom field**:
A named property that a Library defines for its assets, of one type: keyword,
text, date, number (whole or with a fraction), boolean or URL. An asset can have
one value in it, or several if the field allows it, and the field can have a
color that sets it apart from the others. A text, date or boolean field takes
one value and has no Presets.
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
results grid's Group and Sort, or the nav's Library and Settings menus; its
trigger shows the current choice.
_Avoid_: Dropdown, Select (a select is a form's field).

**Pin**:
The point of a Location, placed by clicking a map or from a place-name search.
_Avoid_: Coordinates, Lat/Long in user-facing text.

**Plotted point**:
Where the map draws an asset of a search: at the asset's own GPS position, or,
when it has none, at the Pin of its Location. Counts on the map count plotted
points.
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
The small still image standing for an asset in the grid and on the map. It is
made of the Latest version, for a Video of one of its Sampled frames. Each older
Version keeps its own, shown in the Detail panel.
_Avoid_: Thumbnail, Poster.

**Large Preview**:
The Preview's picture at about twice its size, for the grid on high-density
screens. It is made and kept together with the Preview.
_Avoid_: Retina preview, 2x preview.

**Raw original**:
An original that holds a camera's unprocessed sensor data, which neither a
browser nor the Library can show as it is. Its asset, a **raw asset**, is a still
image like any other, shown by its Camera picture.
_Avoid_: Negative, RAW image.

**Camera picture**:
The full picture that a camera put inside a Raw original. The Library saves a
copy in its Storage and shows, measures and edits that copy instead of the
original. It can be smaller than what the sensor recorded.
_Avoid_: Embedded JPEG, Thumbnail, Preview (the grid's small image), Proxy.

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
A Person whose average face is close enough to the viewed Person's that they may
be the same, offered under the Results title to merge or to keep as different.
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
person in one pane can be dragged onto a person in the other.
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
Person, a folder's path, an album, a Location, a Triage subset or the Search
text, with the way back to the results without that scope. A Filtered search's
is "Search results" over its Search filters.
_Avoid_: Header, Banner, Scope bar.

**Selection**:
The assets a Batch op acts on, in one of two forms: the assets picked in the
grid or by a Select button, or, after Select all, everything the results hold,
shown in the grid or not, but its Exclusions. A new search clears it.
_Avoid_: Batch as a noun for the assets (the op is a Batch op), Result set,
Marked, Checked.

**Select all**:
The act, and the button beside the results' total, that makes the Selection
everything the results hold. Unpicking an asset afterwards ends it: the
Selection is then the assets shown in the grid, without that one and without
the Exclusions. A Describe search has none: Select strong takes its place.
_Avoid_: Select everything, Check all, Mark all.

**Select strong**:
The act, and the "Strong matches only" button in a Describe search, that picks
the Strong matches in place of the Selection, shown in the grid or not.
_Avoid_: Select best, Select top.

**Select visible**:
The act, and the "Visible" button, that adds the assets on screen to the
Selection. An asset is on screen when at least 80% of its preview is. It is not
offered where every result is on screen.
_Avoid_: Select page, Select loaded, Select shown.

**Exclusion**:
An asset taken out of the Selection after Select all without ending it, by a
modified click or a box in the grid, which then shows a minus where the check
was. A Batch op leaves every excluded asset as it is. Picked assets have none:
there an asset is unpicked.
_Avoid_: Deselected, Skipped, Unchecked, Omitted.

**Batch op**:
An operation on the Selection: Move, Move to Trash, Add to album, Remove from
album, Set location, Remove from location, Set date taken, Date shift, Edit
fields and Export; outside the Trash, Curate selected too; in Triage, Sort; in
the Trash, Purge and Restore. Stack, Unstack and Curate selected are of picked
assets alone, and Stack and Unstack do not take those that Select strong picked.
After Select all or Select strong every Batch op but Curate selected is confirmed
first, by a dialog that says how many assets it takes.
_Avoid_: Bulk action, Mass action, Batch alone.

**Undo**:
The button on the message that reports a change to the Library, which takes the
change back. It puts back only what is still as the change left it, and says how
much it left. The account that made the change is offered it for as long as the
message lasts, and in the Library history for up to an hour, where an Admin is
offered that of every account. The Edit panel and Curation each have an Undo of
their own.
_Avoid_: Revert, Restore (from the Trash), Rollback.

**Move**:
Putting an asset in a folder, which takes it out of the one it was in. Nothing
else is a Move: an asset is added to an album, or its Location is set, and it
stays in its folder. An External asset is never moved, and nothing is moved into
an External folder.
_Avoid_: Move for an add to an album or a set of a Location; File, Transfer.

**Actions menu**:
The Batch ops' menu of what changes the Selection's place, Date Taken, fields or
Stack: Move to folder, Move to album, Set location, Set date taken, Edit fields,
Stack together and Unstack. Only Move to folder starts a Move. The album item
adds, and its dialog and messages say "add".
_Avoid_: Move to menu, Destination menu, Add menu.

**Date shift**:
Moving the Date Taken of every asset of the Selection whose time is known by the
same amount, for example to correct a camera's wrong clock. In the Tools menu it
is Shift date taken. It changes only the Library, never an original file.
_Avoid_: Date change, Time adjustment.

**Export**:
A copy of assets downloaded to the user's computer: the Selection, the one asset
on show in Asset detail, or a folder with every folder below it, the root
folder's being the whole Library. It is of Export files, all together, or an
Export tree, which mirrors the Library's folders, with the assets of the root
folder in one named "root". Each asset is exported as the file of its Latest
version, or from Asset detail as that of the Version on show. It changes nothing
in the Library, needs no Permission, and takes nothing from the Trash.
_Avoid_: Backup, Save, Download alone (the button of the dialog and of Asset detail).

**Recent destination**:
A folder assets were last moved into from this browser, listed in the dialog
where a Move's folder is chosen. Each Library has its own, and the server keeps
none.
_Avoid_: Recent folder, Last folder, Favorite.

**Search text**:
What the user types into the nav's quick search input while it searches by
Keyword, or the Advanced search's field for it: Search terms, optionally joined
by `OR`, excluded with a leading `-`, or quoted into a phrase. The quick search
searches the view it is typed in, never the trash, and an Advanced search what
Search in picks. The Advanced search labels its field Keywords, and so does the
Search text's chip in a Filtered search's Results title: a label of those two
and no term.
_Avoid_: Query, Search string in user-facing text.

**Advanced search**:
The panel under the nav's quick search, opened by All options in its menu, that
combines Search filters into one search, and the search it runs. It searches the
assets that Search in picks, never the trash, narrowed by every filter at once.
_Avoid_: Filter panel, Search builder, Query builder in user-facing text.

**Search in**:
The first row of the Advanced search, which picks the assets the search covers:
Library, the sorted assets; Triage, the triaged ones; or All, both. A pick lasts
for the search it is made for. A Guest, who sees no triaged asset, has no such
row. Library is a label of this row alone: the term Library stays the whole of
it, Triage and Trash included.
_Avoid_: Scope, Search scope, Mode.

**Search filter**:
One thing a search narrows by: a Description, the Search text, one folder (with
the folders below it), people (all of them, or any of them), Locations (any of
them), Field values (any of those in one Custom field, and all of the fields), a
Date Taken range or a Date Imported range of whole days. Every filter must hold
for an asset to match. Only Presets, and the Yes and No of a boolean field, can
be used in a search. They are picked in the explorer, one for each Custom field,
also within an album or a Triage subset. Only a link picks several values of one
field.
_Avoid_: Facet, Criterion, Condition.

**Filtered search**:
A search with a Description, whatever else it holds, a Field value, a date
range, two people or more, two Locations or more, or more than one of the Search
text, a folder, a person and a Location: one that no single scope names. Its
Results title shows each Search filter as a chip that removes it.
_Avoid_: Advanced search when referring to the results, Combined search, Multi-search.

**Description**:
The words that say what a photo shows ("woman in a park"), written into the
nav's quick search input while it searches by Describe, or the Advanced search's
Describe field. It is not matched against names or words, as the Search text is,
but against how the still images look.
_Avoid_: Prompt, Caption, Query, Semantic query.

**Describe search**:
A search with a Description: the still images that look like it among the assets
its other Search filters match. The filters, the Search text included, decide
which assets are in it and nothing of their order. It opens by Similarity, and
ends at a match threshold and a result limit, both Settings, its Weaker matches
last. It is laid out on the grid, never on the map, and never searches the
trash. Videos and animated images are never in it.
_Avoid_: Semantic search, AI search, Visual search, Smart search in user-facing text.

**Weaker match**:
A result of a Describe search whose Similarity is under a set fraction, a
Setting, of the best match's. The Weaker matches are the end of the results,
under the header "Weaker matches" with their count; none is hidden. In a sorted
or grouped Describe search they are sorted and grouped apart, after the other
matches.
_Avoid_: Poor match, Bad match, Low-confidence result, Irrelevant result.

**Strong match**:
A result of a Describe search that is not a Weaker match. The Strong matches
come first and have no header.
_Avoid_: Best match (the one at the top), Good match, Top result.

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
orders a search by Search text, never a Describe search.
_Avoid_: Rank, Score, Weight in user-facing text.

**Similarity**:
How much a still image looks like a Description. It is the order a Describe
search opens in, most alike first, and the order within each group of a grouped
one; no other search has it.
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
The settings page of the Settings, "System Defaults" in the app, an Admin's
alone.
_Avoid_: Default Configuration, Settings page.

**Default**:
A Library setting's value saved on Defaults, which a Library follows where it
has no Library override. Not the Setting's default, which Reset fills in.
_Avoid_: Inherited value, Global value.

**Library override**:
A Library's own value of a Library setting, set by an Admin on its
"Library Features" page for a Feature, or "Library Overrides" for any other
Setting. Saving the Default's value removes it.
_Avoid_: Library setting (a Setting of that scope), Custom value.

**Library statistics**:
The settings page, "Library Statistics" in the app, that shows every account
but a Guest how many assets the current Library holds, how large their files
are, of all Versions, and what they are by state, type and year.
_Avoid_: Repo stats, Dashboard, Analytics.

**User Preferences**:
The settings page, "User Preferences" in the app, that every account has of
its own. It lists the keyboard shortcuts, and each account changes the keys of
most of them for itself.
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
Where a docked panel sits: left, right, top or bottom. The explorer and the
Detail panel each have their own. The Edit panel has none: it takes the side
opposite the Detail panel's.
_Avoid_: Layout (the results' Grid or Map), Position, Arrangement, Orientation.

**Asset detail**:
The dialog that shows one asset at full size, stepping to the previous or next
asset of the results.
_Avoid_: Lightbox, Image detail, Viewer.

**Detail panel**:
One of Asset detail's two docked panels, with the Edit panel, holding the
asset's People, its values in Custom fields, its Details and its Versions.
_Avoid_: Metadata panel, Info panel, Sidebar.

**Face highlight**:
A Face's box drawn on the media, with its Person's name in a badge under it.
_Avoid_: Bounding box, Face box, Tag in user-facing text.

**Edit panel**:
One of Asset detail's two docked panels, in which a user with Edit images
changes a still image's Edit: its sections Crop & rotate, Light, Color and
Effects, with Undo and Redo. Every change is held until Done saves them as a new
Version, or Cancel drops them.

**Edit**:
A still image's adjustments, made in the Edit panel on the Latest version. Done
renders them into a new Version, on which the controls start at zero again. No
file is ever overwritten. It is not the Edit button beside a Filtered search's
chips, which opens the Advanced search.
_Avoid_: Recipe, Develop settings, Adjustment layer in user-facing text.

**Version**:
One of the files that an asset has had, numbered from 1, its imported original.
A new one comes from an edit, an upload or an older version made latest again,
and can have one comment. Asset detail can show an older one, and compare it with
the Latest version. An External asset has no Versions.
_Avoid_: Revision, Copy, Stack (several assets), Edit; schema version.

**Latest version**:
The Version with the highest number, which is what the asset is everywhere in
the app. It alone can be deleted, and never the original.
_Avoid_: Current version, Top version, Active version, Primary (a Stack's).

**Effects**:
The Edit panel's section of Sharpen, Clarity, Vignette and Grain.

**Crop tool**:
The Edit panel's tool that shows the whole image on Asset detail's stage under a
crop rectangle to move and resize; a drag outside the rectangle rotates the
image.

**Level tool**:
The Edit panel's Level: a line drawn along something level or plumb
sets Straighten so that the line becomes horizontal or vertical, whichever is
nearer.

**Show original**:
How Asset detail shows an asset's original, Version 1, in place of its Latest
version: while its key or button is held, or from one click on the button to the
next. It is there for a still image whose Latest version is another file, but not
for a Guest. Before/After in the Edit panel compares with the Latest version.
_Avoid_: Before (the Latest version without the unsaved changes of an Edit).

**View settings**:
Which details the grid shows under each asset, chosen per browser tab in the
⚙ View popover. They are not Settings.
_Avoid_: Display options, Grid options, View options.

**Browse**:
The view of the sorted library, where the explorer finds assets by folder,
album, Person, Location or Field value. It shows the triaged assets, the Triaged
folders and the Triaged Locations beside the sorted ones until "Show triaged items" is
turned off in the ⚙ View popover, a choice each browser remembers.
_Avoid_: Browse mode, Repository view in user-facing text.

**Triage**:
The view of imported assets not yet sorted. A triaged asset moved into a folder
stays in Triage; only sorting takes it out. The explorer there manages folders,
Locations and People, and searches each among the triaged assets alone, as the
quick search typed there does. It is a Feature: a Library with Triage off has
nothing in it.
_Avoid_: Triage mode, Inbox, Unsorted.

**Sort**:
To take a triaged asset out of Triage into the sorted Library: nothing but its
Undo puts it back. One in no folder lands in the root folder. Its button reads
"Move … out of Triage", with the number it sorts. It is not the results' Sort,
the Choice menu that orders them.
_Avoid_: Release, Publish, Approve, File; Move alone, which puts an asset in a
folder and sorts nothing.

**Triaged folder**:
A folder created in Triage that has never held a sorted asset or a folder of
Browse, itself or in a folder below it. Triage lists it, and Browse only while
"Show triaged items" is on. Once it holds either, it is a folder like any other,
with every folder above it. Adoption does the same: a folder added in Browse
under its name, beside it, adds nothing and takes it into Browse. Only the Undo
of the change that took it into Browse makes it a Triaged folder again, and only
while it holds neither.
_Avoid_: Triage-only folder, Staged folder, Pending folder, Hidden folder.

**Triaged Location**:
A Location created in Triage that has never held a sorted asset, or a Category
created in Triage that has held Triaged Locations alone. It is listed and
adopted as a Triaged folder is, and made triaged again by an Undo on the same
terms. Text that names a Category that is one says "Triaged Category".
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
each of the asset's Triage to-dos; an asset with none has no row. The "Triage
To-dos" switch of View settings shows it.
_Avoid_: Warnings, Issues row, Status.

**Triage summary**:
The sentence above Triage's results, while they are all of Triage, stating how
many assets are in triage and how many of them have each Triage to-do; each of
those counts above zero shows its Triage subset. Last comes the number of
Duplicate sets in the whole Library, if there are any.
_Avoid_: Banner, Callout, Tally, Info message.

**Triage-only notice**:
The warning above Triage's results while they are narrowed (by a scope, a filter
or a map area), saying they are only the triaged assets, with a link to the same
search in Browse, triaged items shown. It stands in the results title.
_Avoid_: Banner, Filter warning.

**Empty state**:
What the grid shows when results find nothing: an icon, a line and the ways on.
The whole of Triage shows its Triage summary instead.
_Avoid_: Popup, Placeholder, No results message, Triage empty state.

**First-use guide**:
The short introduction under the picture of an empty Library, with a section for
each main way of working that the account can use there.
_Avoid_: FTE guide, First-load guide, Onboarding, Tutorial, Help.

**Help**:
The pages in the app that explain how to use it. A Guest sees only those about
what a Guest can do.
_Avoid_: Documentation, Manual, Guide (the First-use guide).

**Sequence**:
Still images in triage, all of one owner's, that the import found shot as one
scene: close in time by the camera's own clock, on the same camera or both
naming none, and looking alike; or, for images with no capture time, looking
alike among the recently imported images of their size. An image is in at most
one Sequence. It leaves the Sequence when it is sorted, or kept in a Curation of
all of the Sequence's frames.
_Avoid_: Batch (a Batch op is the Selection's), Burst, Stack (which a person makes), Group, Series.

**Stack**:
Assets that a person put together so that the results show one of them, the
**Primary**, for all. They are in one folder, and all in Triage or all out of
it. An asset is in at most one Stack. A Batch op on the primary takes every
asset of the Stack.
_Avoid_: Set (a Curation set is the frames being compared), Group, Burst,
Collection.

**Primary**:
The asset that stands for its Stack in the results. The others are **hidden** by
it, but where a search finds one of them and not the primary: that one is then
shown itself. All of them, the Primary too, are the Stack's **members**.
_Avoid_: Cover (a Person's), Main, Top, Key photo; Child, Duplicate for a hidden
asset.

**Duplicate set**:
Photos in a Library that show the same picture at different sizes or
compressions, offered so that one is kept.
_Avoid_: Sequence (different shots of a scene), Stack (which a person makes),
Duplicate for a file with identical content.

**Copy**:
A photo in a Duplicate set.
_Avoid_: Version (of one asset), Frame.

**Dismissed pair**:
Two photos that a person said are not duplicates.
_Avoid_: Ignored, Hidden.

**Scene embedding**:
A vector a vision model computes over a whole still image, describing its
content and layout. Two Scene embeddings of one model compare by cosine
similarity; embeddings of different models never compare, even where the two
models' vectors are of one length. A frame has one per Scene model.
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
The modal where the user keeps the best frames of a Curation set and moves the
rest to Trash. The button that opens it on picked assets reads "Curate
selected", and the one that opens it on the queue "Curate all 3 sequences", with
the count.
_Avoid_: Culling, Review.

**Curation set**:
The frames being compared: the members of one Sequence still out of the trash,
the first of them when it has very many, or the still images among the assets
picked in Triage or Browse, without External assets.
_Avoid_: Batch (a Batch op is the Selection's), Group.

**Sequence rail**:
The column of Curation listing the Sequences it opened to walk. Picked assets or
a single Sequence have none.
_Avoid_: Sequence panel, Queue panel, Sidebar.

**Pick**:
A frame the user keeps. A set can have several. Its button and its mark read
"Keep".
_Avoid_: Winner, Best.

**Compared-against frame**:
The frame held in the stage's left pane to compare the focused frame against.
Its mark reads "Comparing against". Holding it there keeps nothing: Resolve
keeps only the Picks.
_Avoid_: Pinned frame (a **Pin** is a Location's), Reference.

**Bundle**:
The frames of a Curation set whose main problem is the same. Curation shows them
as one group under the problem's name, and never says "Bundle".
_Avoid_: Stack, Group, Batch.

**Contender**:
A frame of a Curation set in no Bundle.
_Avoid_: Candidate (a Sequence's and a face match's word).

**Loupe**:
The lens that rides with the pointer over a frame on Curation's stage and shows
the spot under it at the original's pixels, or a multiple of them.
_Avoid_: Magnifier, Magnifying glass, Zoom (the stage's zoom to a Person's
face).

**Histogram**:
Four plots of an image's luminance, red, green and blue values. The fractions of
crushed and blown pixels appear beneath the plots. Curation shows the
measurements from import. The Edit panel measures the image as it is drawn.
_Avoid_: Levels, Tone curve.

**Clipping blink**:
The marks that flash over the blown highlights and crushed shadows of an image
on a stage, at the levels the measurement counts them. The Histogram is its
switch.
_Avoid_: Blinkies, Zebra, Clipping warning, Overexposure mask.
