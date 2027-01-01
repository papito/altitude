---
title: System Defaults
group: Run Altitude
guests: false
needs: Admin
---

System Defaults holds the Settings of the whole server, such as how often it checks Watch folders. Altitude works well
without any change here. Come here if something does not suit you.

![The System Defaults page.](system-defaults "1240x960")

## Change a Setting

1. Click **Settings** in the bar at the top, then **Defaults** with the label **System**.
2. Change the value. The text under each field explains it.
3. Click **Save** at the end of the page.

To go back to the value that Altitude came with, click **Reset** beside the field, then **Save**. The
Features have no **Reset** button: check them all instead, as they all start turned on.

Most changes take effect as soon as you save. If one needs a restart of the server, the page says so under the field.

## Which Libraries it changes

- **System-wide** Settings have one value for the whole server.
- All the others are Defaults: each Library follows them, unless it has a value of its own. An
  [Override](24-libraries.md#change-a-setting-for-one-library) gives it one, and so does its
  [Features page](24-libraries.md#turn-a-feature-on-or-off).

If only one Library needs another value, change it there and not here.

## Settings you may want to change

| Setting | Why |
|---|---|
| The Features, at the top | To choose what new Libraries start with. Read [Good to know](#good-to-know) first |
| Describe match threshold | To [find more photos](07-search.md#describe-a-photo), lower it. To find fewer, raise it |
| Duplicate sensitivity | To find more [duplicates](12-duplicates.md), raise it. To find fewer, lower it |
| Match raw files and JPEGs | To show a raw photo and its JPEG as duplicates |
| Tile URL | To take the map from a server of your own. The usual one on the internet sees which places you view |
| Place-name search | To turn off the search for places, which sends what you type to a service on the internet |
| Watch folder scan interval | To find new files sooner, or to let the server work less |
| External folder scan interval | The same for [External folders](05-external-folders.md) |
| External folder removal limit | To [go on hold](05-external-folders.md#when-files-go-missing) less often, raise it |
| External folder recovery window | To keep lost items longer than 30 days |
| Library history | To keep the [history](27-history.md) for more or less than 90 days |

## Good to know

- **If you turn a Feature off here, it goes off in every Library that follows the Default.** With Triage, all the items
  in it move out, and [you cannot undo that](24-libraries.md#before-you-turn-triage-off). The page says how many before
  you save.
- Most new values count from now on, and do not change what is done already, such as the faces that Altitude has found.
- If you keep a history for fewer days, older entries are deleted. **If you shorten the External folder recovery window,
  lost items whose days are then over are purged for good.**

## Related pages

- [Libraries, Features and Overrides](24-libraries.md) explains how one Library can differ.
