# Feature reviews: summary

Eight independent reviews of commit `30cc7aad`, each by one agent in a worktree of its own, on 2026-12-22 and 23. This
file ranks their findings across features and lists the themes that more than one review raised. The evidence, the
reproductions and the recommended fixes are in the reviews; a finding is cited here by its id.

| Review | Ids | Critical | High | Medium | Low |
|---|---|---|---|---|---|
| [Face detection](review-face-detection.md) | FD-1 to FD-9 | | 1 | 4 | 4 |
| [Face matching](review-face-matching.md) | FM-1 to FM-10 | | 1 | 4 | 5 |
| [Search](review-search.md) | SR-1 to SR-7 | | | 4 | 3 |
| [In-place image editing](review-image-edits.md) | IE-1 to IE-10 | | | 4 | 6 |
| [Library folders](review-library-folders.md) | LF-1 to LF-8 | | 1 | 4 | 3 |
| [Watch folders, External folders, External recovery](review-watch-external-folders.md) | WE-1 to WE-6 | 1 | | | 5 |
| [Security and user permissions](review-security-permissions.md) | SEC-1 to SEC-7 | | | 2 | 5 |
| [Sequence detection for Curation](review-sequence-detection.md) | SQ-1 to SQ-7 | | 1 | 3 | 3 |
| **All** | 64 findings | 1 | 4 | 25 | 34 |

## Overall assessment

The application is in good health where it is hardest to get right. No review got past a Permission gate or a Library
boundary, and none found a race in the locking paths it was able to run. The reviews found one way to lose a user's
file: WE-1. The server-side cores held under heavy checks:

- **Face matching:** a random walk of 12,000 operations kept every stored count and cover right.
- **Search:** 786 walks by cursor returned each match exactly once.
- **Watch folders:** a `kill -9` in the middle of an import lost nothing.
- **Image edits:** the render recovered from a stop and from a kill.
- **Permissions:** none of a few hundred hand-made requests from eleven accounts got past a gate.

The findings sit in four places:

- **One data loss**, narrow but real: a video still being written into a Watch folder that deletes its files after
  import (WE-1).
- **Inputs with no bound**: one request, or one ordinary large Library, can make a healthy instance slow or
  unresponsive (LF-1, LF-2, SR-3, SEC-2).
- **What the models decide**: grayscale images are refused outright (FD-1), the face embedding's input departs from
  the model's reference (FD-3), and Sequences join pictures that are not one scene (SQ-1, SQ-2). No labelled data
  exists to measure any of the three.
- **The browser's request lifecycle**, which no test exercises: searches that are never sent or stop paging (SR-1,
  SR-2), and an editing session lost on a failed save (IE-1).

## Recommended priorities

### First: small fixes, most of them tried during the review

Each takes hours (effort S) unless noted. "Tried" means that the reviewer applied the fix, saw the reproduction pass,
and reverted it.

| # | Finding | Severity | Why now |
|---|---|---|---|
| 1 | **WE-1**, with **WE-2**: a video still being written is imported truncated, and a Watch folder set to delete its files then deletes it | Critical | The only loss of a user's file. WE-1 is effort M (delay and verify again before each deletion, refuse incomplete containers); WE-2 (more names in the ignore list) takes an hour and narrows it at once. |
| 2 | **SEC-2**: a login token with a deeply nested footer overflows the stack before it is authenticated | Medium | Reachable by anyone, with no account. One check in `PasetoService.readToken` (tried), and a pinned Jackson. |
| 3 | **FD-1**: no single-channel image of 50 px or more can be imported | High | A whole class of ordinary files is refused as "Unknown error". One conversion (tried) and one test. |
| 4 | **LF-1**: on SQLite a folder's subtree read scans every folder for each folder it returns | High | 6.6 s a click at 5,000 folders and 127 s at 20,000, then HTTP 500 for the tree. A change of the join (tried on SQLite: 2,696 ms to 22 ms); check it on PostgreSQL. |
| 5 | **FM-1**: a merge while an import is in flight leaves the Person's count low for good | High | The one way the stored People numbers go wrong. Counting from the Faces fixes it (tried); `docs/faces.md` calls the state passing and needs the correction too. |
| 6 | **SEC-1**: Setup accepts a submission from a page of another site | Medium | A page open in the installer's browser can create the first Admin. `Origin` and `Content-Type` checks now, the setup token later (M). |
| 7 | **SR-3**, with **LF-2**: Search text of any size is kept in a memo bounded by count; the folder tree has no depth limit | Medium | A Guest can pin gigabytes of heap; one upload can leave a Library's folder tree answering 500. Both are caps (LF-2 is S to M). |
| 8 | **SR-1** and **SR-2**: the next page is asked for with the wrong search; the third quick search is never sent | Medium | The only ways the review found for the grid to show something other than what the user asked for. `hx-sync="queue last"` fixed SR-2 (tried). |
| 9 | **IE-2** and **IE-1**: the Edit panel's canvas is aliased; a failed save discards every held change | Medium | IE-2 is one word (`"medium"`, measured). IE-1 is the one way a user loses real editing work, for example on a Done after a deploy. |
| 10 | **LF-3**, **LF-4**, **FD-2**, **SQ-5**, **SR-4** | Medium, Medium, Medium, Low, Medium | Each has a failing test in its review and a fix of a few lines. |

### Next: findings that need a decision before code

- **Discard** (FM-2, FM-3). The server discards anyone, the action cannot be undone, the discarded Faces show in no
  panel, and the face comes back as a new Unknown person at the next import. Decide what Discard promises; then guard
  it on the server (S) and give a way back (M).
- **Undated Sequences** (SQ-1, High, M). Images with no capture time pair by likeness alone against up to 10,000
  earlier images of their size: 152 different photos gave six Sequences, none true. Bound the path by recency, and
  decide whether likeness alone may join images into a chain.
- **Long Sequences** (SQ-3, M). A Sequence of more than 100 frames cannot be finished once 100 Picks stand in its
  window.
- **Render failures** (IE-3, S to M). Any failure is recorded as permanent, and the previous edited images are
  deleted. Decide which failures retry.
- **Per-Face files** (FD-4, then FD-5). Three of the four files stored for each Face are never read, and they are
  99.9% of the bytes. Storing the display image alone also removes the heap risk of Videos and the cause of FD-2.
- **What a Guest and another Library may learn** (SEC-4, SEC-5, and the Guest reads by ID that READINESS records).

### Then: structural work that several findings wait on

1. **A labelled evaluation set** for faces and for bursts, with a harness. FD-3 and SQ-2 change thresholds or
   vectors, and neither review could measure the effect. No default should move before it exists.
2. **A way to run a model stage again on stored assets, and a record of which model made each vector** (see the theme
   below). With no users yet, no migration is owed, so this is cheapest now.
3. **Browser-level tests of the request lifecycle** for search and for the Edit panel, and a shader parity test (IE).
4. **Model-based random tests.** The random walk written for face matching found nothing wrong and is ready to adopt.
   The Watch/External review recommends the same tool, through the two plans that already exist
   (`plans/todo/recovery-crash-and-random-scan-checks.md`, `plans/todo/failure-scenarios.md`).
5. **PostgreSQL.** No review ran it (see the last section).

## Themes across reviews

### Inputs that a single request controls have no limit

| Finding | What is unbounded | What happens |
|---|---|---|
| SEC-2 | The login token's size and nesting | A 500 and 130 KB of log for each anonymous request |
| SR-3 | Search text, and the memo of typed terms | Gigabytes of heap, from a Guest |
| LF-2 | The depth of the folder tree | The tree and the Move to folder dialog answer 500 for the whole Library |
| WE-4 | The directory an Admin types | An unlimited walk on the request thread |
| FM-4 | The list of People in the Change combobox | 7 MiB of HTML at 20,000 people, on each opening |
| SQ-4 | The pairs read for one undated import | 10,000 embedding pairs inside the serialized completion |

READINESS already records the missing request body caps and rate limits. These six are places where the feature
itself lacks a limit. One shared rule ("every list, text and depth that a request sets has a cap, and a test
at the cap") would cover them and the next ones.

### No model stage can be run again, and no vector records which model made it

- Face detection cannot be run again on stored assets, so every fix to the detector or the embedding reaches new
  imports only (FD, section 4).
- Nothing records which model made a stored face embedding (FM-5) or Scene embedding (SQ-6). A model file in place is
  checked by size alone.
- Sequences cannot be assigned again, so a better rule does not reach what is already in Triage (SQ, priority 5).
- FD-3 changes every face vector and needs both of the above before it can ship.

### The browser writes its state before the server answers, and no test covers it

SR-1, SR-2 and SR-4 (the search parameters store), IE-1 and IE-8 (the Edit panel's save and its render poll) and LF-6
(the grid after the folder on show is deleted) all leave the page in a state that no longer matches the server, after
a request failed, was dropped, or changed what the page shows. The JS tests cover the stores in isolation. The image
editing review counts about 3,700 lines of Edit panel code with no automated test.

### A failure is final, or does not say why

- FD-1 and FD-2 drop a whole asset as "Unknown error" or "Same person detected twice".
- IE-3 records any render failure as permanent. IE-7 refuses a save with no reason.
- SR-5 and SR-6 show a generic failure for unusable Search text and for a link to something deleted.
- LF-4 refuses the name "root" as a duplicate that no list shows. LF-7's refusal speaks of "selected assets".

### A rule lives in one layer only

- Discard's "fewer than 3 photos" rule is in a template alone (FM-2). The security review names it as the one control
  whose condition the server does not enforce on its own.
- A Sequence header's Curate button follows the search's matches, not the Sequence's frames (SQ-7).
- Routes act on People who are no longer live (FM-6).

### Names and IDs disagree at the seams

A directory name with a leading or trailing space is mirrored trimmed and compared untrimmed (LF-3). The root folder's
stored name is silently reserved (LF-4). On a case-insensitive file system, an ID spelled in upper case reaches a file
that the check guards only under its lower-case spelling (SEC-3).

### Guides and plans that understate a problem

| Record | What it understates |
|---|---|
| `docs/faces.md`, on a merge during an import | FM-1: the low count is permanent, not passing |
| `docs/sequences.md`, on Keep all past the window | SQ-3: the Sequence cannot be finished |
| `plans/done/curation-review-findings.md`, items 15 and 17 | SQ-5, SQ-4 |
| `docs/READINESS.md`, cookies and "a sibling subdomain" | Cookies are not scoped by port, so another service on the same host name receives the session token (security review, section 3) |
| `docs/READINESS.md`, dependencies | `jackson-databind` 2.13.0, the one transitive library that parses input before authentication (SEC-2) |
| `plans/todo/kept-original-file-fallbacks.md` | IE-10: it describes Kept originals, which this commit does not have |

## Worth preserving

Each review lists its own. These explain why the cores held:

- **One home for each rule.** Search goes through one relation and one statement builder, so pages, counts, map points
  and operations on a whole search cannot disagree. Folders have one turn for every writer of the tree and one fold
  for names.
- **`RouteTableTests`**, which fails on a route with no row, on a gate that differs from its row, and on a route that
  tells another Library's ID from an unknown one.
- **Two guards on every file the pipeline moves or discards**, which is why nothing writes to an External folder's
  directory.
- **Counts computed from the rows on each read** (folders), and the lesson of FM-1, where a stored count went wrong.
- **Restart recovery** in the edit render queue and in Watch folder imports.
- **The guides.** Every reviewer relied on them, and the few places where they were wrong are in the table above.

## What no review verified

- **PostgreSQL** was read, never run. Waiting on it: the rewrite of LF-1, the lock interleavings (FM-8 needs two
  connections), SR-7, the cost of SQ-4, the vector index, and every statement that differs between the engines.
- **Linux, Windows, Docker and the packaged jars.** Everything ran on macOS from the build. SEC-3 depends on the file
  system, and SEC-6 on Docker.
- **Browsers other than headless Chromium**, and any GPU but this machine's (IE-2, IE-4).
- **Real scale with real photos.** The sample Library has about 150 images, with no dates or places and nearly every
  face a different person, so recall of face recognition and of Sequences is unmeasured.
- **Not read or not exercised:** in the Watch/External review, the relocation, moves, returns, refreshes and history
  classes line by line, and Purge now and the end of a Recovery window; the Move to folder dialog's interactions; the
  Crop tool's gestures and the curve editor; the Curation modal.

## Reproductions

Each confirmed finding carries its reproduction in its review: the test, or the HTTP steps, and the output. No
experiment remains in the working tree. The probe tests, trial fixes and harnesses themselves were left in the review
session's scratch folder, `/private/tmp/claude-501/s/657177454947/scratchpad/agents/`, which a reboot clears.
