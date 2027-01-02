---
title: Select items and act on many at once
group: Organize
guests: false
---

Select several items to do the same thing to all of them, such as moving them to a folder. You can use the menus above
the grid, or drag the items to where they belong.

![Four selected photos and the Actions menu.](select-actions "1240x960")

## Select items

- **One by one**: hold <kbd>Shift</kbd> and click each item. Click it again in the same way to take it out.
- **Select by drawing a box**: start on an empty spot of the grid and drag a box over the items. To start on an item,
  or to keep what is already selected, hold <kbd>Shift</kbd>.
- **Deselect**: hold <kbd>Ctrl</kbd>, or <kbd>Cmd</kbd> on a Mac, and click a selected item or drag a box over several.
- **All on the screen**: click **Visible** above the grid.
- **All in the results**: click **All**, or press {select-all}. This includes the items further down that you have not
  seen yet. Before Altitude changes anything, it says how many items there are and asks you to confirm. You cannot use
  **Stack together** or **Curate selected** after **All**.

To select nothing again, click the **×** beside **Selected**.

If you [describe a photo](07-search.md#describe-a-photo) to find it, **Strong matches only** takes the place of **All**.

## Select all but a few

1. Click **All**.
2. Hold <kbd>Ctrl</kbd>, or <kbd>Cmd</kbd> on a Mac, and click each item to leave out, or drag a box over several.

**If you click with <kbd>Shift</kbd> alone, Altitude also deselects results the grid hasn’t loaded yet.**

## Choose what to do

The menus appear above the grid once something is selected. You see only what your
[Permissions](23-accounts.md#what-each-permission-allows) and the Library's Features allow.

| Click | To | Needs |
|---|---|---|
| **Actions**, **Move to folder** | [move the items to a folder](15-folders.md) | Organize |
| **Actions**, **Move to album** | [add the items to an album](16-albums.md) | Organize |
| **Actions**, **Set location** | [say where the items belong](17-locations.md) | Organize |
| **Actions**, **Set date taken** | [give the items the same date](#set-the-date) | Edit metadata |
| **Actions**, **Edit fields** | [fill in Custom fields](19-custom-fields.md) | Edit metadata |
| **Actions**, **Stack together** | [show the items as one](13-stacks.md) | See that page |
| **Actions**, **Curate selected** | [compare photos](12-curation.md#compare-photos-of-your-choice) | See that page |
| **Tools**, **Shift date taken** | [correct the dates](#correct-wrong-dates) | Edit metadata |
| **Tools**, **Export** | [download the items](20-export.md) | Nothing |
| **Trash** | [move the items to the Trash](21-trash.md) | Trash. For items in Triage, see below |

To move items that are still in Triage to the Trash, you need Curate all, or Curate own if you imported them. If you do
it in Browse, you need the Permission Trash too.

## Drag items

1. Select the items. To drag a single item, you do not have to select it.
2. Drag any one of them. The others come along, and a number shows how many there are.
3. Drop them on a folder, an album, a Location or the value of a Custom field on the left. Or drop them on **Trash** in
   the bar at the top.

If you need another tab, hold the items over it until it opens.

A drop needs the same Permission as the menu. If you drag an item that is not selected, only that item goes.

## Set the date

`needs: EditMetadata`

Use this if Date Taken is missing or wrong. To give several items the same date:

1. Select the items, then click **Actions** and **Set date taken**.
2. Enter the date. If you do not know the time, leave it blank. Altitude then shows the day alone.
3. Click **Set**.

For a single item, open it and use the [Detail panel](08-asset-detail.md#read-about-the-item). Click the pencil beside
the date, or **Set date taken** if there is no date. Then click **Save**. In a [stack](13-stacks.md), this changes only
the item you opened.

You can [undo](#take-it-back) either one. The date changes only in the Library, never in the file.

## Correct wrong dates

`needs: EditMetadata`

Use this if the camera's clock was wrong.

1. Select the items, then click **Tools** and **Shift date taken**.
2. Enter the correct date and time for the earliest item with a known time.
3. Click **OK**. All the dates with a known time move by the same amount. Altitude skips items without a date or a known
   time.

This changes only the Library too, never the files.

## Take it back

Click **Undo** in the message at the bottom, or press {undo-change} while you see it.

If the message is gone, you still have about an hour:

1. Click **Settings** in the bar at the top, then **History** with the label **User**.
2. Click the change, then **Undo**. [Statistics and History](27-history.md#find-an-entry) explains how to find it.

A change without an **Undo** button cannot be taken back this way. [Trash, purge and Undo](21-trash.md) says what you
can still do.

## Good to know

- If you open a folder or start a search, the selection is lost. Altitude asks first. You can change tabs on the left.
- Items in an [External folder](05-external-folders.md) cannot be moved to another folder or to the Trash. They stay
  where they are, and the message says so.

## Related pages

- [Triage](11-triage.md) explains how to move many new items into the rest of the Library.
