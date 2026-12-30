import { Alpine } from "./lib/alpine.esm.min.js"
import { externalHistory } from "./alpine/components/external-history.js"
import { libraryHistory } from "./alpine/components/library-history.js"
import { startNavPage } from "./nav-page.js"

Alpine.data("externalHistory", externalHistory)
Alpine.data("libraryHistory", libraryHistory)

startNavPage()
