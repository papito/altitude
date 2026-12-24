/**
 * What a dialog submits, and what becomes of it (`js/fragments/dialog-operations.js`). A press that was not made for the dialog
 * submits nothing (`js/common/stray-press.js`). The dialog closes on a success, stays for a refusal that answers the form again,
 * and stays for a success that has more to say, which is announced all the same. The time is the suite's. Run by `make test-js`.
 */
import { beforeEach, mock, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, StandInElement } from "./stand-ins.mjs"

standInForBrowser()
const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const {
    isDialogOperationRequest,
    registerDialogKind,
    settleDialogOperation,
    trackDialogOperationRequest,
} = await import(`${js}fragments/dialog-operations.js`)

let isActive
let closed
let now = 0
mock.method(performance, "now", () => now)
registerDialogKind("modal", {
    createHandle: () => ({
        isActive: () => isActive,
        shownAt: 0,
        close: () => closed++,
    }),
})

beforeEach(() => {
    isActive = true
    closed = 0
    // Long after the dialog was shown
    now = 5_000
})

/** Whether a dialog's operation is sent, `pressed` so long after the dialog was shown, by the event that htmx had it from */
function isSent(sourceEvent, { after = 5_000 } = {}) {
    now = after
    const fragmentEl = new StandInElement()
    Object.assign(fragmentEl, { removeAttribute() {} })
    fragmentEl.dataset.appFragment = "modal"
    const ctx = { sourceElement: { closest: () => fragmentEl }, sourceEvent }
    let isDropped = false

    trackDialogOperationRequest({
        detail: { ctx },
        preventDefault: () => (isDropped = true),
    })
    assert.equal(isDialogOperationRequest({ detail: { ctx } }), !isDropped)
    return !isDropped
}

/** A click of the page, `detail` times in a row at that place; 0 is a key's press of a button */
function click(detail) {
    const event = new CustomEvent("click", { detail })
    document.dispatchEvent(event)
    return event
}

/** The submit of a form by a button that has the last click of the page, or by Return in a field of a form with none */
const submit = ({ isByButton = true } = {}) => ({
    type: "submit",
    submitter: isByButton ? { contains: (el) => el === document } : null,
})

test("A double click sends only one request from a button or form submit button", () => {
    assert.equal(isSent(click(1)), true)
    assert.equal(isSent(click(2)), false)
    assert.equal(isSent(click(3)), false)

    click(1)
    assert.equal(isSent(submit()), true)
    click(2)
    assert.equal(isSent(submit()), false)
})

test("Clicks and keypresses cannot submit during the first half second after the dialog opens", () => {
    for (const press of [click(1), click(0)]) {
        assert.equal(isSent(press, { after: 450 }), false)
        assert.equal(isSent(press, { after: 550 }), true)
    }
    click(1)
    assert.equal(isSent(submit(), { after: 450 }), false)
    assert.equal(isSent(submit(), { after: 550 }), true)
})

test("A dialog's automatic opening request is sent immediately", () => {
    assert.equal(isSent(new Event("load"), { after: 10 }), true)
    assert.equal(isSent(undefined, { after: 10 }), true)
})

test("Enter in a field can submit after an earlier click", () => {
    document.activeElement = { closest: () => ({}) }
    try {
        // A double click that selected what is in the field, in a form with no button to press
        click(2)
        assert.equal(isSent(submit({ isByButton: false })), true)
        assert.equal(
            isSent(submit({ isByButton: false }), { after: 100 }),
            true,
        )
        // Return presses the form's button too, which counts no click
        click(0)
        assert.equal(isSent(submit(), { after: 100 }), true)
        click(2)
        assert.equal(isSent(submit(), { after: 100 }), false)
    } finally {
        delete document.activeElement
    }
})

/**
 * Submits a dialog's form and settles it with an answer: `retarget` puts the answer in the form's place, and `detail` is its
 * success detail. `isOpenStill` says whether the dialog is there by then. A refusal has its `status` and plain `text`, and
 * `failureEvent` is the event the dialog declares for it. `redirect` is the page that a success goes to
 */
function settle({
    retarget,
    detail,
    isOpenStill = true,
    status = 200,
    text = "",
    failureEvent,
    redirect,
}) {
    const formEl = new StandInElement()
    Object.assign(formEl, { removeAttribute() {}, closest: () => formEl })
    formEl.dataset.appFragment = "modal"
    formEl.dataset.appSuccessEvent = "DONE_EVENT"
    formEl.dataset.appClosedMessage = "Made"
    if (failureEvent) {
        formEl.dataset.appFailureEvent = failureEvent
    }
    const ctx = { sourceElement: formEl }
    const told = []
    let isSwapped = true

    trackDialogOperationRequest({ detail: { ctx }, preventDefault() {} })
    Object.assign(ctx, {
        request: { action: "/merge" },
        response: {
            status,
            headers: new Headers({
                "Content-Type": "text/plain",
                ...(detail && { "App-Success-Detail": JSON.stringify(detail) }),
            }),
        },
        hx: { retarget, redirect },
        text,
    })
    isActive = isOpenStill
    settleDialogOperation(
        { detail: { ctx }, preventDefault: () => (isSwapped = false) },
        { dispatch: (name, said) => told.push([name, said]) },
    )
    return { told, closed, isSwapped }
}

test("A success is announced with the server's detail and closes the dialog", () => {
    assert.deepEqual(settle({ detail: { message: "Done" } }), {
        told: [["DONE_EVENT", { message: "Done" }]],
        closed: 1,
        isSwapped: true,
    })
})

test("A rejected submission replaces the form and shows no success message", () => {
    assert.deepEqual(settle({ retarget: "this" }), {
        told: [],
        closed: 0,
        isSwapped: true,
    })
})

test("A successful response with follow-up content replaces the form and keeps the dialog open", () => {
    assert.deepEqual(settle({ retarget: "this", detail: { kept: 1 } }), {
        told: [["DONE_EVENT", { kept: 1 }]],
        closed: 0,
        isSwapped: true,
    })
})

test("A success after closing still announces the result without replacing another dialog's content", () => {
    assert.deepEqual(
        settle({
            retarget: "this",
            detail: { kept: 1 },
            isOpenStill: false,
        }),
        {
            told: [["DONE_EVENT", { kept: 1 }]],
            closed: 0,
            isSwapped: false,
        },
    )
})

test("A success that redirects leaves the page from its open dialog, and from a closed one only when asked", () => {
    const shown = []
    Alpine.store(Const.state.snackbar, {
        add: (type, message, action) => shown.push({ type, message, action }),
    })
    const left = mock.fn()
    globalThis.location = { assign: left }
    try {
        assert.equal(settle({ redirect: "/made" }).isSwapped, true)
        assert.deepEqual(shown, [])

        assert.equal(
            settle({ redirect: "/made", isOpenStill: false }).isSwapped,
            false,
        )
        const [{ type, message, action }] = shown
        assert.deepEqual([type, message], ["success", "Made"])
        assert.equal(left.mock.callCount(), 0)
        action.run()
        assert.deepEqual(left.mock.calls[0].arguments, ["/made"])
    } finally {
        delete globalThis.location
    }
})

test("A refusal after closing still announces its field error or notice", () => {
    const warned = []
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => warned.push([type, message]),
    })
    // The elements of the answer, by the selector that finds each
    const answer = {
        "div.error": [{ textContent: " The path is taken " }],
        "[data-app-refusal]": [{ textContent: "The files changed" }],
    }
    globalThis.DOMParser = class {
        parseFromString() {
            return {
                querySelectorAll: (selector) =>
                    selector.split(", ").flatMap((one) => answer[one] ?? []),
            }
        }
    }
    try {
        const { told, isSwapped } = settle({
            retarget: "this",
            isOpenStill: false,
        })
        assert.deepEqual([told, isSwapped], [[], false])
        assert.deepEqual(warned, [
            ["warning", "The path is taken The files changed"],
        ])
    } finally {
        delete globalThis.DOMParser
    }
})

test("A dialog with a failure event announces the server's error without reporting it separately", () => {
    const reported = []
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => reported.push([type, message]),
    })
    const { told, closed: closedBySettle } = settle({
        status: 404,
        text: "Person not found",
        failureEvent: "FAILED_EVENT",
    })
    const [[name, { failure, close }]] = told
    assert.deepEqual(
        [name, failure, closedBySettle, reported],
        [
            "FAILED_EVENT",
            {
                status: 404,
                contentType: "text/plain",
                text: "Person not found",
                path: "/merge",
            },
            0,
            [],
        ],
    )

    close()
    assert.equal(closed, 1)
    isActive = false
    close()
    assert.equal(closed, 1)
})
