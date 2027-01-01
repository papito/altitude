---
title: Accounts and Permissions
group: Run Altitude
guests: false
needs: CreateUsers or CreateGuests
---

Everybody who uses Altitude needs an account. Its type and its Permissions decide which Libraries a person sees and what
they can do there.

![The account form with its Permissions.](account-form "1106x895")

Click **Users** in the bar at the top to see the accounts. An Admin sees all of them. A User sees only those that they
added themselves.

## Choose the account type

- **Admin** can do everything in every Library. Only an Admin can change or delete accounts, change the
  [System Defaults](25-defaults.md), and set up [backups](26-backups.md), Watch folders and External folders.
- A **User** gets a separate set of [Permissions](#what-each-permission-allows) for each Library.
- **Guest** can only look and [export](20-export.md). A Guest sees neither Triage nor the Trash, and only the latest
  version of a photo.

## Add an account

1. Click **Users** in the bar at the top, then **Add User**. The button has this name for Guests too.
2. Fill in the name, the username, the email address and a password. **Generate** makes a password, and **Show** lets
   you read it.
3. Choose the account type.
4. Check each Library that the account may open. For a User, also check the Permissions in it. **All** gives every one.
5. Click **Add User**.
6. Tell the person their username and password yourself. Altitude sends no email.

If you are a User, you can give only the Permissions that you have yourself. Ask an Admin to change an account that you
added.

An Admin also sees two switches:

- **Create Libraries** lets a User make new Libraries. They get every Permission in the ones they make. This is not a
  Permission, as it belongs to no Library.
- **Access to every new Library** opens each Library that is made from now on to the account. For a User, choose the
  Permissions beside it.

## What each Permission allows

| Permission | What a User can do with it |
|---|---|
| Import | [Upload](03-import.md) photos and videos |
| Curate own | Trash, [compare](12-curation.md) and stack items in Triage, but only those that they imported |
| Curate all | The same with everyone's items in Triage |
| Organize | Move items to folders, albums and Locations, and out of Triage. Stack items. Merge and hide people |
| Edit metadata | Fill in [Custom fields](19-custom-fields.md), set and correct dates, name people and correct faces |
| Manage metadata | Add, change and delete the Custom fields themselves |
| Create Users | Add Users |
| Create Guests | Add Guests |
| Trash | [Move items to the Trash](21-trash.md) and restore them, if they are out of Triage |
| Purge | **Delete items in the Trash for good** |
| Edit images | [Edit photos](09-edit-image.md), and add or delete [versions](10-versions.md) |

Without any Permission, a User can still look at everything in the Library, also in Triage and the Trash, and export.

## Change an account

`needs: Admin`

Click **⋯** on the account's card, then **Edit…**. The items that the person imported stay in their Libraries, whatever
you change.

- If you make a **User** a Guest or an Admin, their Permissions are gone. If you change them back to a User, check the
  Permissions again.
- If an **Admin** becomes a User or a Guest, their Watch folders and External folders are paused. Another Admin can
  resume them.

If somebody forgot their password, click **⋯**, then **Set password…**. They have to log in again everywhere.

## Close an account

`needs: Admin`

Click **⋯** on the account's card:

- **Deactivate** logs the person out everywhere and keeps them out. Their items and Permissions stay, and **Reactivate**
  lets them in again. An Admin's Watch folders and External folders are paused, and stay so until you resume them.
- **Delete…** removes the account for good. Its items stay in their Libraries. They now belong to you, as do its Watch
  folders and External folders. **You cannot undo this.**

If you are not sure, deactivate. You cannot deactivate or delete your own account.

## Related pages

- [Libraries, Features and Overrides](24-libraries.md) explains how to set up a Library.
- [Password, theme and keyboard shortcuts](22-account.md) is for everyone's own account.
