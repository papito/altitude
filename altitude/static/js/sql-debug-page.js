import { Alpine } from "./lib/alpine.esm.min.js"
import { sqlDebugPage } from "./alpine/components/sql-debug-page.js"
import { startNavPage } from "./nav-page.js"

Alpine.data("sqlDebugPage", sqlDebugPage)

startNavPage()
