import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 134, "batch-ops": 112, lead: 98 }
const STEPS = { controls: 108, "batch-ops": 84, lead: 69 }
const STRONG_STEPS = { controls: 111, "batch-ops": 94, lead: 76 }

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
