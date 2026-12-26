export function createRepeatedClickGuard() {
    let isRunOnWrite = false

    return function drops({ detail, onWrite, onButton }) {
        if (detail <= 1) {
            isRunOnWrite = detail === 1 && onWrite
            return false
        }
        return isRunOnWrite && onButton
    }
}
