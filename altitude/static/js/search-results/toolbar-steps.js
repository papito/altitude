import { Const } from "../constants.js"

/**
 * What the toolbar gives up as the results pane narrows, in order: each with the pane's width, in rem, below which it
 * goes. The words of `controls`, of `batch-ops` and of `lead` (the total and the Triage actions) give way to icons;
 * `lines` are the hairlines between the groups, once even the icons can need a second line.
 *
 * Set by the widest toolbar of the view, so a selection changes no other button: assets selected, a total of 10000+ and,
 * in Browse, an album's or a Location's removal. A control that is added or widened means measuring them again.
 */
const TRIAGE_STEPS = { controls: 132, "batch-ops": 109, lead: 86, lines: 62 }
const STEPS = { controls: 101, "batch-ops": 78, lead: 53, lines: 48 }

/**
 * Writes the steps in force on the body, which holds both copies of the Batch ops: the one in the footer, outside the
 * pane, shrinks with its twin in the toolbar. The window's width would not do, as the explorer takes some of it.
 */
export function writeToolbarSteps({ toolbarEl, view }) {
    const remPx = parseFloat(
        getComputedStyle(document.documentElement).fontSize,
    )
    const width = toolbarEl.offsetWidth / remPx
    const steps = view === Const.views.triage ? TRIAGE_STEPS : STEPS

    document.body.dataset.toolbarShrunk = Object.keys(steps)
        .filter((step) => width < steps[step])
        .join(" ")
}
