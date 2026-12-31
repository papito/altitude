import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"

export function setControlHidden(el, isHidden) {
    const hadFocus = el.contains(document.activeElement)
    el.hidden = isHidden
    if (isHidden && hadFocus) {
        focusBack(
            document.querySelector(`[${Const.attributes.detailPanelToggle}]`),
            isLastPressByPointer(),
        )
    }
}
