# Kept originals: check the hard-link fallback where links are refused

## Goals

A Kept original (https://github.com/papito/altitude/pull/79) gets its file as a hard link to the edited image's
original, or a full copy when the file system refuses a link. The tests run where links work. Check the fallback once,
on the file systems where people keep a Data directory and links fail or behave differently.

## What to look at

- A Data directory on exFAT (no hard links), on an SMB share from macOS, and on NTFS under Windows.
- On each, save an Edit and check:
  - the Kept original's file is a copy, or a link where one works;
  - its Preview is there;
  - Restore reverts the image;
  - Purge removes only the Kept original's files.
- Disk use after purging the edited image: the Kept original must still open.
- An isolated server on its own port and Data directory, never the dev server. The memory notes of this repository say
  how to run one.

## What to deliver

A short table of file system against result. A defect it finds is fixed in its own change, with a test where one can
be written.

## Out of scope

- The future Object store, which has no hard links and will need its own copy of a Kept original.
- A sweep for orphan files left by a crash between writing a Kept original's files and its commit. It is already a
  READINESS gap.
