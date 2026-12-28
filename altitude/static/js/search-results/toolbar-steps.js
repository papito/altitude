import { Const } from "../constants.js"

const TRIAGE_STEPS = { controls: 138, "batch-ops": 115, lead: 92, lines: 67 }
const STEPS = { controls: 108, "batch-ops": 85, lead: 59, lines: 53 }
const STRONG_STEPS = { controls: 112, "batch-ops": 94, lead: 65, lines: 54 }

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
