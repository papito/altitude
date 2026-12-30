import { createUndoAction } from "../../assets/undo.js"
import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { isModalActive } from "../../common/modal.js"
import { reloadNav } from "../../common/navigation.js"
import { reportHttpFailure } from "../../common/request-failure.js"
import { announcePolitely, showSuccessSnackBar } from "../../common/snackbar.js"
import { Const } from "../../constants.js"
import { http } from "../../http/client.js"
import { daysOf } from "./library-history-days.js"
import {
    NO_FILTER,
    chipsOf,
    cleared,
    fieldText,
    filterIn,
    instantOf,
    queryOf,
    quickRange,
    rangeLabel,
    spanAround,
    without,
} from "./library-history-filter.js"

export function libraryHistory() {
    let page = null
    let reading = null
    let isNameInAddress = false
    let isUndoing = false
    let externalEntryId = null

    return {
        filter: filterIn(window.location.search),
        range: NO_FILTER,
        now: new Date(),
        options: { people: [], groups: [] },

        init() {
            page = this.$root.dataset
            this.options = optionsIn(this.$root)
            this.resetRange()
            this.$watch("filter", () => this.resetRange())
            listAnew([...listOf().children])
            document.body.addEventListener(
                Const.events.externalFoldersChanged,
                ({ detail }) => this.onExternalChange(detail),
            )
        },

        get chips() {
            return chipsOf(this.filter, this.options)
        },

        get whoLabel() {
            const { who } = this.filter
            const one = this.chips.find(({ key }) => key.startsWith("who "))
            return who.length > 1
                ? `${who.length} selected`
                : (one?.label ?? "Anyone")
        },

        get kindLabel() {
            const chips = this.chips.filter(({ key }) =>
                key.startsWith("kind "),
            )
            return chips.length > 1
                ? `${this.filter.kind.length} kinds of change`
                : (chips[0]?.label ?? "Any change")
        },

        get whenLabel() {
            return rangeLabel(this.filter)
        },

        get fromField() {
            return fieldText(this.range.from)
        },

        get toField() {
            return fieldText(this.range.to)
        },

        get isBackwards() {
            const { from, to } = this.range
            return Boolean(from && to) && new Date(from) >= new Date(to)
        },

        get rangeErrorId() {
            return this.isBackwards ? "historyRangeError" : null
        },

        isPicked(box) {
            return this.filter[box.name].includes(box.value)
        },

        pick(box) {
            this.pickAll(box.name, [box.value], box.checked)
        },

        pickGroup(box) {
            this.pickAll("kind", kindsBeside(box), box.checked)
        },

        pickAll(name, values, isOn) {
            const others = without(this.filter[name], values)
            this.change({
                ...this.filter,
                [name]: isOn ? [...others, ...values] : others,
            })
        },

        paintGroup(box) {
            const kinds = kindsBeside(box)
            const picked = kinds.filter((kind) =>
                this.filter.kind.includes(kind),
            )
            box.checked = picked.length === kinds.length
            box.indeterminate = picked.length > 0 && !box.checked
        },

        isRange(button) {
            const { from, to } = quickRange(button.dataset.appRange, this.now)
            return this.filter.from === from && this.filter.to === to
        },

        pickRange(button) {
            this.now = new Date()
            this.change({
                ...this.filter,
                ...quickRange(button.dataset.appRange, this.now),
            })
        },

        pickEnd(field) {
            if (!field.validity.valid) {
                return
            }
            this.range = { ...this.range, [field.name]: instantOf(field.value) }
            if (!this.isBackwards) {
                this.change({ ...this.filter, ...this.range })
            }
        },

        resetRange() {
            const { from, to } = this.filter
            this.range = { from, to }
        },

        typeName(field) {
            this.change(
                { ...this.filter, name: field.value },
                { isTyping: true },
            )
        },

        endTyping() {
            isNameInAddress = false
        },

        removalLabel(chip) {
            return `Remove filter: ${chip.label}`
        },

        removeChip(chip) {
            const root = this.$root
            const at = this.chips.findIndex(({ key }) => key === chip.key)
            this.change(chip.without)
            this.$nextTick(() => {
                const left = root.querySelectorAll("[data-app-history-chip]")
                const next = left[Math.min(at, left.length - 1)]
                ;(next ?? firstPicker(root)).focus()
            })
        },

        clearFilters() {
            this.change(NO_FILTER)
            firstPicker(this.$root).focus()
        },

        onToggle(event) {
            this.now = new Date()
            this.resetRange()
            if (event.newState === "open") {
                const panel = event.target
                const first =
                    panel.querySelector(":checked, [aria-pressed='true']") ??
                    panel.querySelector("input, button")
                first.focus()
            }
        },

        onFocusOut(event) {
            const picker = event.currentTarget
            if (event.relatedTarget && !picker.contains(event.relatedTarget)) {
                picker.querySelector("[popover]").hidePopover()
            }
        },

        change(filter, { isTyping = false, entryId = null } = {}) {
            const isSame = queryOf(filter) === queryOf(this.filter)
            this.filter = filter
            if (isSame) {
                if (entryId && !this.reveal(entryId)) {
                    this.load({ entryId })
                }
                return
            }
            this.load({
                entryId,
                onLoaded: () => {
                    const url = `${window.location.pathname}?${queryOf(filter)}`
                    if (isTyping && isNameInAddress) {
                        window.history.replaceState(null, "", url)
                    } else {
                        window.history.pushState(null, "", url)
                    }
                    isNameInAddress = isTyping
                },
            })
        },

        onAddressChange() {
            isNameInAddress = false
            this.filter = filterIn(window.location.search)
            this.load()
        },

        async load({ entryId = null, onLoaded = () => {} } = {}) {
            const down = entryId ? `&entryId=${entryId}` : ""
            const answer = await this.read(
                `${page.appEntriesUrl}?${queryOf(this.filter)}${down}`,
                () => {
                    this.filter = filterIn(window.location.search)
                },
            )
            if (!answer) {
                return
            }
            listAnew(answer)
            onLoaded()
            if (!isModalActive()) {
                announcePolitely(shown())
            }
            this.reveal(entryId)
        },

        async showMore(button) {
            if (reading) {
                return
            }
            const answer = await this.read(button.dataset.appMoreEntries)
            if (!answer) {
                return
            }
            button.remove()
            const added = list(answer.filter((el) => !el.matches(".empty")))
            const nextEl = added[0] ?? entriesIn(listOf()).at(-1)
            focusBack(rowOf(nextEl), isLastPressByPointer())
            announcePolitely(moreShown(added.length))
        },

        toggleEntry(row) {
            openRow(row, row.getAttribute("aria-expanded") !== "true")
        },

        showAround(button) {
            const entryEl = button.closest("[data-app-history-entry]")
            const span = spanAround(entryEl.querySelector("time").dateTime)
            this.change(
                { ...NO_FILTER, ...span },
                { entryId: entryEl.dataset.appHistoryEntry },
            )
        },

        showEntry(button) {
            const { appShowEntry, appHiddenBy } = button.dataset
            const hiding = appHiddenBy.split(" ").filter(Boolean)
            this.change(cleared(this.filter, hiding), { entryId: appShowEntry })
        },

        openExternalHistory(button) {
            // Safari does not focus a clicked button, and the dialog gives the
            // focus back to what had it
            focusBack(button, isLastPressByPointer(), { preventScroll: true })
            externalEntryId = button.closest("[data-app-history-entry]").dataset
                .appHistoryEntry
            htmx.ajax("GET", button.dataset.appExternalHistory, {
                target: "#modalContent",
                swap: "innerHTML",
            })
        },

        onExternalChange({ message }) {
            showSuccessSnackBar(message)
            this.load({ entryId: externalEntryId })
            reloadNav(page.appRepoId, page.appNavEntry)
        },

        async undoEntry(button) {
            if (isUndoing) {
                return
            }
            isUndoing = true
            const { appUndoEntry } = button.dataset
            const query = queryOf(this.filter)
            let reloading = null
            const readAgain = () => {
                const isListed = queryOf(this.filter) === query
                reloading = this.load({
                    entryId: isListed ? appUndoEntry : null,
                })
            }
            const undoAction = createUndoAction({
                context: { getRepoId: () => page.appRepoId },
            })
            await undoAction(
                appUndoEntry,
                () => {
                    readAgain()
                    reloadNav(page.appRepoId, page.appNavEntry)
                },
                readAgain,
            ).run()
            await reloading
            isUndoing = false
        },

        reveal(entryId) {
            const entries = entriesIn(listOf())
            const entryEl = entries.find(
                ({ dataset }) => dataset.appHistoryEntry === entryId,
            )
            if (!entryEl) {
                return false
            }
            entries.forEach((el) => rowOf(el).removeAttribute("aria-current"))
            const row = rowOf(entryEl)
            row.setAttribute("aria-current", "true")
            openRow(row, true)
            if (!isModalActive()) {
                focusBack(row, isLastPressByPointer(), { preventScroll: true })
            }
            entryEl.scrollIntoView({ block: "center" })
            return true
        },

        async read(url, onFailure = () => {}) {
            reading?.abort()
            const asked = new AbortController()
            reading = asked
            try {
                const { data } = await http.get(url, {
                    responseType: "text",
                    signal: asked.signal,
                })
                const template = document.createElement("template")
                template.innerHTML = data
                return [...template.content.children]
            } catch (error) {
                if (!asked.signal.aborted) {
                    reportHttpFailure(error)
                    onFailure()
                }
                return null
            } finally {
                if (reading === asked) {
                    reading = null
                }
            }
        },
    }
}

const listOf = () => document.getElementById("libraryHistory")

const entriesIn = (el) => [...el.querySelectorAll("[data-app-history-entry]")]

const rowOf = (entryEl) => entryEl.querySelector("[aria-expanded]")

function openRow(row, isOpen) {
    row.setAttribute("aria-expanded", String(isOpen))
    document.getElementById(row.getAttribute("aria-controls")).hidden = !isOpen
}

function list(answer) {
    const listEl = listOf()
    const added = answer.flatMap(entriesIn)
    const entries = added.map((el) => ({
        el,
        at: el.querySelector("time").dateTime,
    }))
    let dayEl = [...listEl.querySelectorAll("[data-app-history-day]")].at(-1)
    const shownDay = dayEl?.dataset.appHistoryDay
    for (const { day, title, ofDay } of daysOf(entries, new Date(), shownDay)) {
        if (title) {
            dayEl = dayElement(day, title)
            listEl.append(dayEl)
        }
        dayEl.querySelector("ol").append(...ofDay.map(({ el }) => el))
    }
    listEl.append(...answer.filter((el) => !el.matches("ol")))
    return added
}

function listAnew(answer) {
    listOf().replaceChildren()
    list(answer)
}

function dayElement(day, title) {
    const dayEl = document.createElement("div")
    dayEl.dataset.appHistoryDay = day
    const heading = document.createElement("h2")
    heading.textContent = title
    dayEl.append(heading, document.createElement("ol"))
    return dayEl
}

const firstPicker = (root) => root.querySelector("[popovertarget]")

function shown() {
    const { length } = entriesIn(listOf())
    if (length === 0) {
        return "No entries match"
    }
    return length === 1 ? "1 entry shown" : `${length} entries shown`
}

function moreShown(number) {
    if (number === 0) {
        return "No more entries"
    }
    return number === 1 ? "1 more entry shown" : `${number} more entries shown`
}

const boxesIn = (el, name) => [
    ...el.querySelectorAll(`input[type="checkbox"][name="${name}"]`),
]

const kindsBeside = (box) =>
    boxesIn(box.closest("[data-app-history-group]"), "kind").map(
        ({ value }) => value,
    )

function optionsIn(root) {
    const optionOf = ({ value, dataset }) => ({
        value,
        label: dataset.appChipLabel,
    })
    return {
        people: boxesIn(root, "who").map(optionOf),
        groups: [...root.querySelectorAll("[data-app-history-group]")].map(
            (groupEl) => ({
                label: groupEl.dataset.appHistoryGroup,
                kinds: boxesIn(groupEl, "kind").map(optionOf),
            }),
        ),
    }
}
