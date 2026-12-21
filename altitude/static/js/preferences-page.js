import { Alpine } from "./lib/alpine.esm.min.js"
import { shortcutEditor } from "./alpine/components/shortcut-editor.js"
import { registerShortcutListeners } from "./listeners/account.js"
import { startNavPage } from "./nav-page.js"

/** User Preferences: the nav, and the Keyboard shortcuts tab with its Change shortcut dialog */
Alpine.data("shortcutEditor", shortcutEditor)
startNavPage()
registerShortcutListeners()
