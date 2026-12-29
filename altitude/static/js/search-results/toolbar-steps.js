import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 143, "batch-ops": 119, lead: 103 }
const STEPS = { controls: 114, "batch-ops": 88, lead: 71 }
const STRONG_STEPS = { controls: 117, "batch-ops": 99, lead: 79 }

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
