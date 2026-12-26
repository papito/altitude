---
name: make-migration
description: Create a database migration for Altitude, as a new schema version with its steps. Use for any change to the schema or its seeds (a table, column, index, constraint, trigger or new Setting), or when stored rows or files must be rewritten on upgrade.
argument-hint: "<what changes in the database>"
---

# Make a migration

Read `docs/migrations.md` and `docs/database.md` first. Their **Do** sections are the rules for versions, scripts and data
steps. This skill is only the order of work.

## 1. Settle the version

If this branch already adds a version that is not on `origin/trunk` (`git fetch` first), put the steps into that one.
Otherwise the number is one higher than the last in `Migrations.VERSIONS`
(`altitude/src/altitude/core/service/migration/Migrations.scala`). If trunk has taken it in the meantime, renumber this
branch's version, its script folders and the test versions.

Ask the user only what the request leaves open and the data depends on, such as the value that existing rows get.

## 2. Change the schema twice

Edit both `all.sql` files as if the change had always been there, then write each engine's script. The key says what the step
does, such as `add-rating`.

If SQL cannot do it, such as when files are read or a value is computed in Scala, add a `DataStep`. Write its integration test
first. If the new column must be `NOT NULL` in the end, use three steps: add it as nullable, fill it, add the constraint.

## 3. Register it

```scala
val VERSIONS: List[MigrationVersion] = List(
  …,
  MigrationVersion(3, List(ScriptStep("add-rating", StepMessage("Add ratings"))))
)
```

Run the `fix-english` skill on the message if you have it.

## 4. Update what depends on it

- The models, DAOs and other code that use the change. For a Setting or a Feature, follow `docs/runtime.md`.
- The statements in **What must stay readable** (`docs/migrations.md`), if the change touches a column they use.
- The test versions (**Trying a Migration**, `docs/migrations.md`): renumber `TestMigrations`, its script folders, and the
  numbers in `MigrationTests`, `StartupTests` and `MigrationServerTests`.
- `docs/READINESS.md`, if an item there is no longer true.

## 5. Check it

1. Compare an upgraded database with a fresh one, on both engines. Name the keys of all the version's scripts, in order:

   ```sh
   .claude/skills/make-migration/compare-schemas.sh <version> <key>...
   ```

   It needs Docker, and touches no existing database. It must print no difference. The order of columns does not count, but a
   seeded table with a new column shows its rows as different: compare those by eye. It does not say which table a line is
   from, and it does not run data steps.
2. Run it again on tables with rows, as a script can pass on an empty table and fail on a full one. Write inserts for the old
   schema that both engines accept, and pass the file as `ROWS=<file>`. The only differences are then these rows, as the
   scripts left them.
3. Run `make compile`, then the focused tests on both engines, with `MigrationTests`, `StartupTests` and `RowColumnTests` among
   them, and `MigrationServerTests`.

Do not try the migration on the user's dev database: it cannot be undone, and the version may still change.

Tell the user the version and its steps, what happens to existing rows, and what the checks showed.
