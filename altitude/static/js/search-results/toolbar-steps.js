import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 128, "batch-ops": 102, lead: 85 }
const STEPS = { controls: 103, "batch-ops": 79, lead: 57 }
const STRONG_STEPS = { controls: 106, "batch-ops": 89, lead: 64 }

export function writeToolbarSteps({ toolbarEl, view }) {
    const remPx = parseFloat(
        getComputedStyle(document.documentElement).fontSize,
    )
    const width = toolbarEl.offsetWidth / remPx
    const steps = stepsOf({ toolbarEl, view })

    document.body.dataset.toolbarShrunk = Object.keys(steps)
        .filter((step) => width < steps[step])
        .join(" ")
}

function stepsOf({ toolbarEl, view }) {
    if (view === Const.views.triage) {
        return TRIAGE_STEPS
    }
    return toolbarEl.querySelector("#selectStrong") ? STRONG_STEPS : STEPS
}
