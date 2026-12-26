const UNTYPED_INPUTS =
    ":not([type='range'], [type='checkbox'], [type='radio'], [type='button'], [type='submit'], [type='reset'], [type='color'], [type='file'], [type='image'])"

export function isTextEditingTarget(target) {
    return Boolean(
        target?.closest?.(
            `input${UNTYPED_INPUTS}, textarea, select, [contenteditable]`,
        ),
    )
}
