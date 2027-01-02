---
title: Custom fields
group: Organize
guests: false
---

Custom fields record what matters to you about your items, such as the client, the event or a note. First somebody adds
a field to the Library. Then everyone with the Permission can fill it in.

![The Custom fields page with three fields.](custom-fields-page "1240x960")

## Add a field

`needs: ManageMetadata`

1. Click **Settings** in the bar at the top, then **Custom Fields**.
2. Click **Add field** and type a name.
3. Choose a type, such as **Keyword** for a word or **Text** for notes. **You can't change the type later.**
4. To offer ready-made values, turn on **Choose values from a list of Presets** and add them. The field then takes no
   other values.
5. Click **Add field**.

**An asset can have several values** lets an item have more than one, such as two events. Not every type has this switch
or Presets.

## Fill in a field for many items

`needs: EditMetadata`

Click the tab **Fields** on the left. It is there once the Library has a field.

- **Presets, Yes or No**: drag the items onto the value, or drag the value onto an item.
- **Other fields**: drag the items onto the field. Then type the value and click **Apply**.

To change several fields at once, or to take values away:

1. [Select the items](14-select.md#select-items), then click **Actions** and **Edit fields**.
2. Beside each field, choose what to do. **Set** replaces the value, **Add** keeps the others, **Remove** takes one away
   and **Clear** takes all away.
3. Click **Apply**.

You can undo each of these.

## Fill in a field for one item

`needs: EditMetadata`

1. Open the item, then press {detail-panel} to open the Detail panel.
2. Under **Fields**, click the value, or **Add** if the field is empty. If you do not see the field, click **Show** or
   **Show all** first. Empty fields then stay in the list for every item, until you click **Hide**.
3. Choose or type the value. If there is a **Save** button, click it.

**You cannot undo a change that you make here.** [History](14-select.md#take-it-back) still shows the former value, but
cuts a long note short.

## Find items by a value

- **Presets, Yes or No**: click a value on the tab **Fields**. Click values of other fields to narrow the results, and
  click the same value again to remove that filter.
- **Words, notes and web addresses that somebody typed**: use the [quick search](07-search.md#search-by-name). You
  cannot search for a typed date or number.

## Change or delete a field

`needs: ManageMetadata`

On the **Custom Fields** page, click **⋯** beside the field, then **Edit…** or **Delete…**.

- **If you delete a field**, every item loses its values in it.
- **If you delete a Preset** in **Edit…**, every item that has it loses it.

The items themselves stay. Altitude says how many lose a value before you confirm. **You cannot undo either one.**

## Good to know

- Guests can see all the values, notes included, on every item that is out of Triage.

## Related pages

- [Select items and act on many at once](14-select.md) explains more ways to select and drag.
