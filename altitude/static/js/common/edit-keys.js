const hooks = {
    isLeaveDialogOpen: () => false,
    closeLeaveDialog: () => false,
    isCropToolOpen: () => false,
    hasHeldEdit: () => false,
    escapeEdit: () => false,
}

export function registerEditKeys(registered) {
    Object.assign(hooks, registered)
}

export function isLeaveDialogOpen() {
    return hooks.isLeaveDialogOpen()
}

export function closeLeaveDialog() {
    return hooks.closeLeaveDialog()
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
