import { dialogSubject } from "./dialog-subject.js"
import { parseFragmentDetail } from "./helpers.js"

const MINUTES_PER_DAY = 24 * 60

/** The minutes between two values of the date field, NaN if one is empty. Read as UTC, as a capture date has no zone */
const minutesBetween = (from, to) =>
    (Date.parse(`${to}Z`) - Date.parse(`${from}Z`)) / 60_000

/** A shift by `minutes` as the dialog says it: "+1 day, 4 hours" */
function shiftInWords(minutes) {
    if (Number.isNaN(minutes)) {
        return "Enter a date and time"
    }
    if (minutes === 0) {
        return "No change"
    }

    const size = Math.abs(minutes)
    const amounts = {
        day: Math.floor(size / MINUTES_PER_DAY),
        hour: Math.floor((size % MINUTES_PER_DAY) / 60),
        minute: size % 60,
    }
    const words = Object.entries(amounts)
        .filter(([, amount]) => amount > 0)
        .map(([unit, amount]) => `${amount} ${unit}${amount === 1 ? "" : "s"}`)

    return `${minutes < 0 ? "−" : "+"}${words.join(", ")}`
}

/**
 * The dialog of a date shift: shows the shift as the user edits the date, and enables OK once the date differs. With no
 * dated asset the dialog has no field. The success detail holds the shift in words, for the snackbar, and the assets or the
 * search it applies to (`dialogSubject`).
 */
export function hydrateShiftDateFragment({ fragmentEl }) {
    const dateEl = fragmentEl.querySelector('[type="datetime-local"]')
    if (!dateEl) {
        return
    }

    const outputEl = fragmentEl.querySelector("output")
    const okEl = fragmentEl.querySelector('[type="submit"]')
    const detail = {
        ...parseFragmentDetail(fragmentEl.dataset.appSuccessDetail),
        ...dialogSubject(fragmentEl),
    }

    const dateChanged = () => {
        const minutes = minutesBetween(dateEl.defaultValue, dateEl.value)
        const shift = shiftInWords(minutes)

        outputEl.value = shift
        outputEl.classList.toggle("none", !minutes)
        okEl.disabled = !minutes
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...detail,
            shift,
        })
    }

    dateChanged()
    dateEl.addEventListener("input", dateChanged)
}
