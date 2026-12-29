# Change a photo's Field

Asset detail shows a photo of an artist at her canvas, with the Detail panel docked on the left. The pointer changes the
Number of prints Field from 3 to 4 and saves it, and Asset detail stays open.

## Shows

The whole of Asset detail above the key legend, in a window of 960 by 720 pixels, which keeps the figure compact: the title bar,
the Detail panel and the photo. The legend is left out, as it names keys that an account can change, and so is the
page behind Asset detail.

## Steps

1. Before the figure starts, the Library gets three Custom fields. A quick search for `75-artist-looking-at-her-canvas` finds the
   photo, and a click opens it in Asset detail.
2. Still before the figure starts, the Person in the photo is named Lydia, and the photo gets these values:
   - Notes (Text): Artist looking at her canvas
   - Prints ordered (Yes/No): Yes
   - Number of prints (Number): 3
3. The Detail panel is opened and docked on the left. The photo is then opened again, so that the panel shows those changes.
4. The pointer rests for 0.8 seconds on the middle of the photo.
5. It moves for 0.9 seconds to the value of Number of prints, 15 pixels from its left edge, and clicks it. The value turns into
   its input, and the figure shows that for 0.6 seconds.
6. Typing 4 replaces the 3, and the Field's Save button appears. The figure shows that for 1 second.
7. The pointer moves for 0.6 seconds to the middle of the Save button, and clicks it.
8. The figure shows the saved value for 3 seconds, with Asset detail still open.

## Checks

- As the figure starts, the Detail panel is open on the left of the photo, the People section shows Lydia, and the Fields
  section holds the three values above.
- After the typing, the input holds 4 and the Save button shows.
- After the click on Save, the row shows 4, the input and the Save button are gone and Asset detail is still open.
- After the figure ends, the photo, opened again, still has 4 prints.
