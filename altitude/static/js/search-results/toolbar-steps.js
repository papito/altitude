import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 138, "batch-ops": 115, lead: 92, lines: 67 }
const STEPS = { controls: 108, "batch-ops": 85, lead: 59, lines: 53 }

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
