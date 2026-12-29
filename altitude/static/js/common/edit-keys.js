const hooks = {
    isCropToolOpen: () => false,
    hasHeldEdit: () => false,
    escapeEdit: () => false,
}

export function registerEditKeys(registered) {
    Object.assign(hooks, registered)
}

export function isCropToolOpen() {
    return hooks.isCropToolOpen()
}

export function hasHeldEdit() {
    return hooks.hasHeldEdit()
}

export function escapeEdit() {
    return hooks.escapeEdit()
}
