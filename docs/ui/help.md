# Help

Each page of Help is a Markdown file in `altitude/resources/help/`. `HelpPages` (`core/models/HelpPage.scala`) reads them
and `HelpText` renders them. `01-tour.md` is the model for structure and tone.

## Do

- **Check every step in the running app before you write it down.** The other guides say where to look, but the app
  decides.
- **Use the words on the buttons and in [CONTEXT.md](../../CONTEXT.md).** "Items" means photos and videos together. Say
  "the bar at the top", not "nav".
- **Keep the text plain and brief, with no jokes.** Leave out how it works inside, numbers nobody needs, and rare cases.
- **On a page for Guests, describe only what a Guest can do, and never mention Versions.** What others can do on the same
  screen goes on a page of its own. Nothing checks the words, only the links.
- **Take a label from the route's gate and `AssetRules`.** Where only one section needs a Permission, label that section,
  not the page.
- **Restart the server to see a changed page or a new screenshot.** The pages are read once, all together, so one faulty
  page breaks all of Help. Run `make check` first: it finds most faults.
- **Keep every entry of the page list a link.** The filter reads only the text of links, so it hides an entry without
  one.

## How to write a page

1. One or two sentences: what this is, and when to use it.
2. The main screenshot.
3. Sections named after tasks, such as "Move items out of Triage", with short numbered steps.
4. "Good to know", only for a surprise that could cost someone work.
5. Links to related pages. Add links to the new page from older ones too.

## Page files

In `12-curation.md` the number sets the page's place and `curation` is its address, so a new number breaks no address,
only the links in other files. The file starts with its facts:

```markdown
---
title: Curation and Sequences
group: Sort and choose
guests: false
needs: CurateOwn or CurateAll
feature: Triage
---
```

- The title is the page's only `h1`, so sections start at `##`.
- Pages with the same `group`, letter for letter, are listed together.
- `needs` and `feature` are optional and make the label under the title. They take the names in the code, and the reader
  sees their labels. With ` or `, any one Permission is enough. If all of several are needed, give the key an indented
  list.
- **A section's label** is a paragraph right under its heading that holds only code spans, such as
  `` `needs: ManageMetadata` `feature: Folders` ``. If all of several are needed, repeat the span.

## Links, keys and screenshots

- Link to a page by its file name, `11-triage.md#heading`, and within a page by `#heading`. The links then work on GitHub
  too. In the app, each anchor gets a prefix, so that no heading takes an ID of the app's own, such as `trash`. Link to
  any other file of the repository by its GitHub URL.
- `{keep-left}` shows the reader's own keys for that shortcut (`Shortcuts.Id`). It works only in the page's text, not
  in a title, heading or screenshot sentence. Write a key that nobody can change as `<kbd>Esc</kbd>`. Backticks are for
  code.
- `![Sentence.](triage-overview "1240x960")` is a screenshot. The sentence is its alt text, and the size is in CSS pixels.
  For a dialog or panel, measure it in the app. Within numbered steps, indent the screenshot as a paragraph of its own.
- **Until its two PNGs exist, a screenshot is a box** of that size with the sentence. `make screenshots SCENE=<name>`, with
  the name from the text, adds both (the `design-screenshot` skill). They replace the box with no change to the text.
