---
title: Versions
group: Look and edit
guests: false
---

A version is a saved copy of a photo or video at a particular point in its history. Altitude keeps versions until
somebody deletes them, so you can go back after an edit. Version 1 is the file that was imported.

![The versions of one photo in the Detail panel.](versions-list "348x357")

The latest version is what everyone sees in the Library, and what an [export](20-export.md) contains. Guests see only
that one, and not that there are others.

A new version comes from:

- [an edit](09-edit-image.md) that you save
- [a file that you upload](#add-a-version-from-a-file)
- [an older version that you make the latest](#go-back-to-an-older-version)

## See an older version

1. Open the item, then press {detail-panel} to open the Detail panel.
2. Under **Versions**, click one. The list is there once an item has more than one version.
3. To see it side by side with the latest version of a photo, click **Compare** under the photo.

Press <kbd>Esc</kbd> to go back to the latest version.

To see only how a photo looked when it was imported, hold {show-original}.

## Download an older version

Rest the pointer on the version in the list and click its download button. **Download Latest Version** above the list
always takes the latest one.

## Go back to an older version

`needs: EditImages`

1. Click the older version in the list.
2. Click **Make latest** under the photo or video.

It is added on top as a new version, and all the others stay. If you go back from version 3 to version 1, you get
version 4 with the same picture as version 1.

## Add a version from a file

`needs: EditImages`

Use this for a photo that you changed in another program. The item stays in its folder, its albums and its Location.

1. Open the item and its Detail panel.
2. Click **Add a new version**.
3. Choose the file, and add a comment if you like.
4. Click **Upload**.

Upload a photo for a photo item, or a video for a video item. A file that is already in the Library as another item is
refused.

## Add a comment

`needs: EditImages`

Under the version, click **Add comment**, type what is special about it and click **Save**. Click the comment to change
it.

## Delete the latest version

`needs: EditImages`

1. Rest the pointer on the latest version in the list and click its delete button.
2. Click **Delete**. The version before it is the latest again.

**This deletes the version and its comment for good.** It does not go to the Trash.

Only the latest version can be deleted. To delete an older one, you first have to delete every version after it. Version
1 always stays.

## Good to know

- When the latest version shows a different picture, Altitude looks for faces again, and corrections to them are lost.
  Going back to an older version does not bring them back.
- An item moves to the Trash with all its versions, and comes back with all of them. If it is
  [purged](21-trash.md#purge-items), they are all gone.
- Items in an [External folder](05-external-folders.md) have no versions.

## Related pages

- [Edit an image](09-edit-image.md) explains the Edit panel.
- [Asset detail](08-asset-detail.md) explains the rest of the screen.
