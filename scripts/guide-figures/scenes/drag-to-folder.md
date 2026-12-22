# Move selected photos to a folder by dragging one

Three photos of a folder are selected. The pointer drags one of them onto another folder in the explorer, and all three move
there: they leave the grid, and both folders' counts change.

## Shows

The whole width of Browse, 480 pixels down from the top of the grid: the explorer's folders and, beside them, the grid with no
toolbar over it. The folder Family Road Trip is open.

## Steps

1. Before the figure starts, a click on Family Road Trip in the explorer opens the folder, and a Shift + Click on each of its
   first three photos selects them.
2. The pointer rests for 0.8 seconds on the middle of the second photo.
3. It presses, then drags for 1.6 seconds to the row of Summer Vacation in Lake Tahoe in the explorer: 60 pixels right of where
   the folder's name starts and 20 pixels above the middle of the row. The app shrinks the dragged photo, hangs it below the
   pointer and writes on it how many photos are moving. The drop goes to the folder under most of the small photo, so the
   pointer stops above the middle of the row.
4. It lets go. The three photos leave the grid and the photos after them move up. Family Road Trip counts three photos fewer
   and Summer Vacation in Lake Tahoe three more.
5. The figure shows that for 2.8 seconds.

## Checks

- Three photos are selected before the pointer presses, and the dragged one is among them.
- While the pointer holds the photo over the folder, the photo says that three are moving, Summer Vacation in Lake Tahoe is
  marked as the drop target, and no photo has left the grid.
- After the pointer lets go, the three photos are gone from the grid, which holds three fewer.
- The count of Family Road Trip is three lower than before, and that of Summer Vacation in Lake Tahoe three higher.
