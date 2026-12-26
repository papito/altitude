import { Const } from "../../constants.js"
import { context } from "../../context.js"
import { numberOfAssets } from "../../common/asset-count.js"
import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { nameKey, partialMatchKey } from "../../common/name-key.js"
import { showErrorSnackBar } from "../../common/snackbar.js"
import { isTextEditingTarget } from "../../common/text-editing.js"
import { http } from "../../http/client.js"

export const LISTBOX_CLASS = "face-listbox"

export const MAX_SHOWN_OPTIONS = 50

export const CREATE_KEY = "create"

let changedByPointer = false

export function assignablePeopleUrl({ repoId, faceId }) {
    const url = `/htmx/people/r/${repoId}/assignable`
    return faceId ? `${url}?faceId=${encodeURIComponent(faceId)}` : url
}

export function parseAssignablePeople(html) {
    const doc = new DOMParser().parseFromString(html, "text/html")

    return [...doc.querySelectorAll('[role="option"][data-person-id]')].map(
        (optionEl) => {
            const name = optionEl.dataset.personName ?? ""
            return {
                personId: optionEl.dataset.personId,
                name,
                nameKey: nameKey(name),
                partialMatchKey: partialMatchKey(name),
                named: optionEl.dataset.personNamed === "true",
                hidden: optionEl.dataset.personHidden === "true",
                suggested: optionEl.dataset.suggested !== undefined,
                coverUrl:
                    optionEl.querySelector("img")?.getAttribute("src") ?? null,
            }
        },
    )
}

export function closeOpenFaceCombobox() {
    const listboxEl = document.querySelector(`.${LISTBOX_CLASS}:popover-open`)
    if (!listboxEl) {
        return false
    }

    listboxEl.hidePopover()
    return true
}

export function clearSelectedFaceRow() {
    const rowEl = document.querySelector(
        `[${Const.attributes.faceRow}][aria-pressed="true"]`,
    )
    if (!rowEl) {
        return false
    }

    const isChanging =
        isTextEditingTarget(document.activeElement) &&
        rowEl
            .closest(`[${Const.attributes.faceId}]`)
            ?.contains(document.activeElement)
    focusBack(rowEl, isChanging && changedByPointer, { preventScroll: true })
    rowEl.click()
    return true
}

export function faceCombobox() {
    let loadToken = 0

    return {
        CREATE_KEY,

        changing: false,
        expanded: false,
        query: "",
        options: [],
        activeKey: null,
        faceOnly: false,
        armedKey: null,

        init() {
            const anchorName = `--face-combobox-${this.faceId}`
            this.$refs.input.style.setProperty("anchor-name", anchorName)
            this.$refs.listbox.style.setProperty("position-anchor", anchorName)
        },

        get faceId() {
            return this.rowEl()?.getAttribute(Const.attributes.faceId) ?? ""
        },

        get rowPerson() {
            const rowEl = this.rowEl()
            return {
                personId: rowEl?.getAttribute(Const.attributes.personId) ?? "",
                name: rowEl?.getAttribute(Const.attributes.personName) ?? "",
                named:
                    rowEl?.getAttribute(Const.attributes.personNamed) ===
                    "true",
                assetCount: Number(
                    rowEl?.getAttribute(Const.attributes.personAssetCount) ?? 0,
                ),
            }
        },

        get wholePerson() {
            return !this.rowPerson.named && !this.faceOnly
        },

        mergesInto(option) {
            return (
                this.wholePerson &&
                option.named &&
                context.holds(Const.permission.organize)
            )
        },

        get listboxId() {
            return `faceListbox-${this.faceId}`
        },

        get suggestedHeadingId() {
            return `faceSuggested-${this.faceId}`
        },

        get suggested() {
            return nameKey(this.query) === ""
                ? this.options.filter((option) => option.suggested)
                : []
        },

        get matches() {
            const key = partialMatchKey(this.query)

            return this.options
                .filter((option) =>
                    key === ""
                        ? !option.suggested
                        : option.partialMatchKey.includes(key),
                )
                .slice(0, MAX_SHOWN_OPTIONS)
        },

        get createName() {
            const name = this.query.trim()
            const { min, max } = Const.people.nameLength

            if (name.length < min || name.length > max) {
                return null
            }

            const key = nameKey(name)
            return this.options.some((option) => option.nameKey === key)
                ? null
                : name
        },

        get createLabel() {
            const { assetCount } = this.rowPerson
            return this.wholePerson
                ? `Rename to “${this.createName}” (${numberOfAssets(assetCount)})`
                : `Use “${this.createName}” for this face only`
        },

        optionSuffix(option) {
            if (!this.wholePerson || this.isArmed(option.personId)) {
                return ""
            }

            const { name, assetCount } = this.rowPerson
            return this.mergesInto(option)
                ? `· merge ${name} (${numberOfAssets(assetCount)})`
                : "· this face"
        },

        optionLabel(option) {
            return this.isArmed(option.personId) ? this.armedLabel : option.name
        },

        get armedLabel() {
            const option =
                this.armedKey &&
                this.options.find((o) => o.personId === this.armedKey)

            return option
                ? `Select again to merge ${this.rowPerson.name} into ${option.name}.`
                : ""
        },

        get keys() {
            return [
                ...this.suggested.map((option) => option.personId),
                ...this.matches.map((option) => option.personId),
                ...(this.createName ? [CREATE_KEY] : []),
            ]
        },

        get activeOptionId() {
            return this.activeKey && this.keys.includes(this.activeKey)
                ? this.optionId(this.activeKey)
                : null
        },

        optionId(key) {
            return `faceOption-${this.faceId}-${key}`
        },

        isActive(key) {
            return this.activeKey === key
        },

        isArmed(key) {
            return this.armedKey === key
        },

        setActive(key) {
            if (key !== this.activeKey) {
                this.armedKey = null
            }
            this.activeKey = key
        },

        rowEl() {
            return this.$root.closest(`[${Const.attributes.faceId}]`)
        },

        async open() {
            changedByPointer = isLastPressByPointer()
            this.changing = true
            this.query = ""
            this.activeKey = null
            this.faceOnly = false
            this.armedKey = null
            this.$refs.input.value = ""
            const token = ++loadToken

            try {
                const response = await http.get(
                    assignablePeopleUrl({
                        repoId: context.getRepoId(),
                        faceId: this.faceId,
                    }),
                )
                if (token !== loadToken || !this.changing) {
                    return
                }

                this.options = parseAssignablePeople(response.data)
            } catch (error) {
                if (token !== loadToken) {
                    return
                }

                console.error("Error loading the assignable people", error)
                showErrorSnackBar("Could not load the people")
                this.reset()
                return
            }

            await this.$nextTick()
            await this.untilShown()
            if (token !== loadToken || !this.changing) {
                return
            }

            this.$refs.input.focus()
            this.showListbox()
        },

        async untilShown() {
            if (this.$refs.input.checkVisibility()) {
                return
            }

            // `x-show` shows on the next frame, or after a timeout in a hidden
            // tab, and a hidden input cannot take the focus
            const nextFrame =
                document.visibilityState === "visible"
                    ? requestAnimationFrame
                    : setTimeout
            await new Promise((resolve) => nextFrame(resolve))
        },

        showListbox() {
            const listboxEl = this.$refs.listbox
            if (listboxEl.isConnected && !listboxEl.matches(":popover-open")) {
                listboxEl.showPopover()
            }
        },

        hideListbox() {
            const listboxEl = this.$refs.listbox
            if (listboxEl.matches(":popover-open")) {
                listboxEl.hidePopover()
            }
        },

        onToggle(event) {
            this.expanded = event.newState === "open"
            if (!this.expanded) {
                this.armedKey = null
            }
        },

        onInput(event) {
            this.query = event.target.value
            this.armedKey = null
            this.activeKey = this.defaultActiveKey()
            this.showListbox()
        },

        toggleFaceOnly() {
            this.faceOnly = !this.faceOnly
            this.armedKey = null
        },

        defaultActiveKey() {
            const key = nameKey(this.query)
            if (key === "") {
                return null
            }

            const exact = this.matches.find((option) => option.nameKey === key)

            return (
                exact?.personId ??
                this.matches[0]?.personId ??
                (this.createName ? CREATE_KEY : null)
            )
        },

        onKeydown(event) {
            if (event.key === "ArrowDown" || event.key === "ArrowUp") {
                event.preventDefault()
                this.showListbox()
                this.moveActive(event.key === "ArrowDown" ? 1 : -1)
            } else if (event.key === "Enter") {
                event.preventDefault()
                if (!this.expanded) {
                    this.showListbox()
                } else if (this.activeKey) {
                    this.pick(this.activeKey)
                }
            }
        },

        moveActive(delta) {
            const keys = this.keys
            if (keys.length === 0) {
                return
            }

            const current = keys.indexOf(this.activeKey)
            const next =
                current < 0
                    ? delta > 0
                        ? 0
                        : keys.length - 1
                    : (current + delta + keys.length) % keys.length
            this.setActive(keys[next])

            this.$nextTick(() =>
                document
                    .getElementById(this.optionId(this.activeKey))
                    ?.scrollIntoView({ block: "nearest" }),
            )
        },

        onOptionClick(event) {
            const key = this.optionKeyOf(event.target)
            if (key) {
                this.pick(key)
            }
        },

        onOptionHover(event) {
            const key = this.optionKeyOf(event.target)
            if (key) {
                this.setActive(key)
            }
        },

        optionKeyOf(target) {
            return (
                target.closest?.("[data-option-key]")?.dataset.optionKey ?? null
            )
        },

        onFocusOut(event) {
            if (!this.$root.contains(event.relatedTarget)) {
                this.hideListbox()
            }
        },

        pick(key) {
            const faceId = this.faceId
            const sourcePersonId = this.rowPerson.personId

            if (key === CREATE_KEY) {
                if (!this.createName) {
                    return
                }

                this.announcePick(
                    this.wholePerson
                        ? {
                              faceId,
                              action: "name",
                              sourcePersonId,
                              name: this.createName,
                          }
                        : { faceId, action: "move", name: this.createName },
                )
                return
            }

            const option = this.keys.includes(key)
                ? this.options.find((o) => o.personId === key)
                : null
            if (!option) {
                return
            }

            if (!this.mergesInto(option)) {
                this.announcePick({ faceId, action: "move", personId: key })
            } else if (this.armedKey !== key) {
                this.setActive(key)
                this.armedKey = key
            } else {
                this.announcePick({
                    faceId,
                    action: "merge",
                    sourcePersonId,
                    destPersonId: key,
                })
            }
        },

        announcePick(detail) {
            this.hideListbox()
            document.body.dispatchEvent(
                new CustomEvent(Const.events.facePersonPicked, {
                    detail: { ...detail, byPointer: changedByPointer },
                }),
            )
        },

        cancel() {
            const faceId = this.faceId
            this.reset()
            document.body.dispatchEvent(
                new CustomEvent(Const.events.faceChangeCancelled, {
                    detail: { faceId, byPointer: changedByPointer },
                }),
            )
        },

        reset() {
            loadToken++
            this.hideListbox()
            this.changing = false
            this.query = ""
            this.activeKey = null
            this.faceOnly = false
            this.armedKey = null
            this.options = []
        },
    }
}
