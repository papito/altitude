import { Alpine } from "./lib/alpine.esm.min.js"
import { helpPages } from "./alpine/components/help-pages.js"
import { startNavPage } from "./nav-page.js"

Alpine.data("helpPages", helpPages)

startNavPage()
