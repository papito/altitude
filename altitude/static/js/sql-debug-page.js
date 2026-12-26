import { Alpine } from "./lib/alpine.esm.min.js"
import { sqlDebugPage } from "./alpine/components/sql-debug-page.js"
import { startNavPage } from "./nav-page.js"

/** The SQL Debug page: its component registered before `startNavPage()` */
Alpine.data("sqlDebugPage", sqlDebugPage)

startNavPage()
