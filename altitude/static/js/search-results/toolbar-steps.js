import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 145, "batch-ops": 121, lead: 104 }
const STEPS = { controls: 115, "batch-ops": 89, lead: 72 }
const STRONG_STEPS = { controls: 119, "batch-ops": 100, lead: 80 }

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
