import { Alpine } from "./lib/alpine.esm.min.js"
import { duplicatesPage } from "./alpine/components/duplicates-page.js"
import { startNavPage } from "./nav-page.js"

Alpine.data("duplicatesPage", duplicatesPage)

startNavPage()
