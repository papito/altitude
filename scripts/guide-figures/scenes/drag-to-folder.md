# Move a photo to a folder by dragging it

The pointer drags one photo onto another folder in the explorer, and the photo moves there: it leaves the grid, and the counts of
both folders change.

## Shows

The whole width of Browse, 480 pixels down from the top of the grid: the explorer's folders and, beside them, the grid with no
toolbar over it. The folder Family Road Trip is open.

## Steps

1. Before the figure starts, a click on Family Road Trip in the explorer opens the folder. No photo is selected.
2. The pointer rests for 0.8 seconds on the middle of the second photo.
3. It presses, then drags for 1.6 seconds to the row of Summer Vacation in Lake Tahoe in the explorer: 60 pixels right of where
   the folder's name starts, on the middle of the row. The app shrinks the dragged photo and hangs it below the pointer. The
   drop goes to the folder under the pointer.
4. It lets go. The photo leaves the grid and the photos after it move up. Family Road Trip's count drops by one, and
   Summer Vacation in Lake Tahoe's count rises by one.
5. The figure shows that for 2.8 seconds.

## Checks

- No photo is selected before the pointer presses.
- While the pointer holds the photo over the folder, the dragged photo shows no photo count, Summer Vacation in Lake Tahoe is
  marked as the drop target, and no photo has left the grid.
- After the pointer lets go, the dragged photo is gone from the grid, which holds one fewer.
- The count of Family Road Trip is one lower than before, and that of Summer Vacation in Lake Tahoe one higher.
