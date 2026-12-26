import { showErrorSnackBar } from "../../common/snackbar.js"
import { loadFlatpickr } from "../../common/vendor-loader.js"

const MONTHS_SHOWN = 2

const ISO_DAY = "Y-m-d"

const MONTHS = [
    "Jan",
    "Feb",
    "Mar",
    "Apr",
    "May",
    "Jun",
    "Jul",
    "Aug",
    "Sep",
    "Oct",
    "Nov",
    "Dec",
]

function dayLabel(isoDay, withYear) {
    const [year, month, day] = isoDay.split("-")
    const label = `${Number(day)} ${MONTHS[Number(month) - 1]}`
    return withYear ? `${label} ${year}` : label
}

function rangeLabel(from, to) {
    if (!from && !to) {
        return ""
    }

    if (!to) {
        return `from ${dayLabel(from, true)}`
    }

    if (!from) {
        return `until ${dayLabel(to, true)}`
    }

    if (from === to) {
        return dayLabel(from, true)
    }

    const sameYear = from.slice(0, 4) === to.slice(0, 4)
    return `${dayLabel(from, !sameYear)} – ${dayLabel(to, true)}`
}

function firstDayOfWeek() {
    const locale = new Intl.Locale(navigator.language)
    const weekInfo = locale.getWeekInfo?.() ?? locale.weekInfo

    return weekInfo ? weekInfo.firstDay % 7 : 0
}

export function dateRange() {
    let picker = null
    let settled = ""

    return {
        from: "",
        to: "",
        open: false,

        get hasRange() {
            return Boolean(this.from || this.to)
        },

        get label() {
            return rangeLabel(this.from, this.to)
        },

        async init() {
            this.setRange(this.$refs.from.value, this.$refs.to.value)
            settled = `${this.from}/${this.to}`

            try {
                await loadFlatpickr()
            } catch (error) {
                console.error(`Error loading the calendar: ${error.message}`)
                showErrorSnackBar("Could not load the calendar")
                return
            }

            if (!this.$root.isConnected) {
                return
            }

            const inputEl = this.$refs.input
            // With no default date, Flatpickr would parse one out of the label
            inputEl.value = ""
            picker = flatpickr(inputEl, {
                mode: "range",
                dateFormat: ISO_DAY,
                showMonths: MONTHS_SHOWN,
                defaultDate:
                    this.from && this.to ? [this.from, this.to] : undefined,
                locale: { firstDayOfWeek: firstDayOfWeek() },
                // In the body, a click on the calendar would light-dismiss the
                // popover that holds this field
                appendTo: this.$root,
                // Keeps Flatpickr's inline position from overriding the CSS one
                position: () => {},
                onOpen: () => this.showCalendar(),
                onClose: (days) => this.onCalendarClosed(days),
                onValueUpdate: (days) => this.onPicked(days),
            })

            const calendarEl = picker.calendarContainer
            calendarEl.popover = "manual"
            calendarEl.setAttribute("role", "dialog")
            calendarEl.setAttribute(
                "aria-label",
                `${inputEl.labels[0].textContent} calendar`,
            )
            calendarEl.setAttribute("x-ignore", "")
            this.showLabel()
        },

        destroy() {
            picker?.destroy()
            picker = null
        },

        setRange(from, to) {
            this.from = from
            this.to = to
            this.$refs.from.value = from
            this.$refs.to.value = to
            this.$refs.from.dispatchEvent(
                new Event("change", { bubbles: true }),
            )
            this.showLabel()
        },

        put(params) {
            const from = params.get(this.$refs.from.name) ?? ""
            const to = params.get(this.$refs.to.name) ?? ""
            const range = `${from}/${to}`
            if (range === settled) {
                return
            }
            settled = range
            this.from = from
            this.to = to
            this.$refs.from.value = from
            this.$refs.to.value = to
            if (from && to) {
                picker?.setDate([from, to], false)
            } else {
                picker?.clear(false)
            }
            this.showLabel()
        },

        showLabel() {
            this.$refs.input.value = this.label
        },

        onPicked(days) {
            const isoDays = days.map((day) => picker.formatDate(day, ISO_DAY))
            this.setRange(isoDays[0] ?? "", isoDays.at(-1) ?? "")
        },

        showCalendar() {
            const calendarEl = picker.calendarContainer
            if (!calendarEl.matches(":popover-open")) {
                calendarEl.showPopover()
            }
            this.open = true
        },

        onCalendarClosed(days) {
            // Flatpickr clears a lone pick right after this callback
            if (days.length === 1) {
                picker.setDate([days[0], days[0]], false)
                this.showLabel()
            }

            const calendarEl = picker.calendarContainer
            if (calendarEl.matches(":popover-open")) {
                calendarEl.hidePopover()
            }
            this.open = false
            this.settle()
        },

        settle() {
            const range = `${this.from}/${this.to}`
            if (range === settled) {
                return
            }
            settled = range
            this.$root.dispatchEvent(
                new CustomEvent("date-range-set", { bubbles: true }),
            )
        },

        onEscape(event) {
            if (!picker?.isOpen) {
                return
            }

            event.preventDefault()
            event.stopPropagation()
            this.focusField()
        },

        focusField() {
            this.$refs.input.focus()
            // Flatpickr opens on focus
            picker?.close()
        },

        clear() {
            picker?.clear(false)
            picker?.close()
            this.setRange("", "")
            this.settle()
        },

        clearFromButton() {
            this.clear()
            this.focusField()
        },
    }
}
