export function getRequestPath(event) {
    return event.detail.ctx.request.action
}

export function getResponseStatus(event) {
    return event.detail.ctx.response?.status
}

export function isRequestSuccessful(event) {
    const status = getResponseStatus(event)

    return status !== undefined && status < 400
}

export function getResponseText(event) {
    return event.detail.ctx.text
}

export function getResponseRetarget(event) {
    return event.detail.ctx.hx?.retarget
}

export function getResponseRedirect(event) {
    return event.detail.ctx.hx?.redirect
}

export function getResponseHeader(event, name) {
    return event.detail.ctx.response?.headers?.get(name) ?? null
}

export function getRequestSource(event) {
    return event.detail.ctx.sourceElement ?? null
}

export function getRequestBody(event) {
    return event.detail.ctx.request.body
}

export function setJsonValue(event, name, value) {
    const { ctx } = event.detail
    // json-enc sends the body's fields as text; only `vals` keep their type
    ctx.vals = { ...ctx.vals, [name]: value }
}
