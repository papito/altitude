import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 132, "batch-ops": 109, lead: 86, lines: 62 }
const STEPS = { controls: 101, "batch-ops": 78, lead: 53, lines: 48 }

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
