import { Alpine } from "./lib/alpine.esm.min.js"
import { copyCommand } from "./common/copy-command.js"
import { goToLogin } from "./common/session.js"
import { http } from "./http/client.js"
import { viewOf } from "./migration/status-view.js"

const TICK_MS = 1000
const RETRY_MS = 1000
const HEALTH_TIMEOUT_MS = 10_000

// A proxy may cut the socket of a long, silent step, which is no reason for an alarm
const LOST_AFTER_MS = 5000

/**
 * The migration page. Each message of its feed (`hx-ws`) is the whole status. It replaces the one before, and `hx-ws` swaps
 * nothing in. `hx-ws` does not reconnect by itself here (`hx-config`), as it would try for ever once the app is served:
 * without a socket the page asks the health check what to do.
 */
function migrationPage() {
    let status = null
    let receivedAt = 0
    // How long ago the status came, in ms: the time of a step with no count goes on meanwhile
    let waited = 0
    let lostTimer = null
    let refusal = null

    return {
        view: null,

        isLost: false,

        // Whether to show the page: its steps are there, or cannot come for now
        isReady: false,

        announcement: "",
        copyLabel: "Copy",

        init() {
            const page = this.$el
            status = { state: page.dataset.appState, steps: [] }
            this.show()

            refusal = page.querySelector("[data-app-refusal]")
            if (refusal) {
                // A reload would otherwise submit the form again
                history.replaceState(null, "", "/")
            }

            page.addEventListener(
                "htmx:ws:before:message:incoming",
                ({ detail }) => {
                    // `hx-ws` waits for this, and would swap in non-JSON
                    detail.waitUntil(
                        detail.message.json().then(
                            (message) => this.receive(message),
                            () => {
                                detail.cancelled = true
                            },
                        ),
                    )
                },
            )
            page.addEventListener("htmx:ws:close", () => this.recover(page))

            setInterval(() => {
                if (status.state === "running" && !this.isLost) {
                    waited = performance.now() - receivedAt
                    this.show()
                }
            }, TICK_MS)
        },

        receive(message) {
            clearTimeout(lostTimer)
            lostTimer = null
            if (message.state !== status.state) {
                refusal?.remove()
            }
            status = message
            receivedAt = performance.now()
            waited = 0
            this.isLost = false
            this.show()
            this.isReady = true
        },

        show() {
            this.view = viewOf(status, { isLost: this.isLost, waited })
            this.announcement = this.view.announcement
            document.title = this.view.tabTitle
        },

        /** Asks the health check until the login page or a new socket can be opened */
        async recover(page) {
            this.isReady = true
            for (;;) {
                lostTimer ??= setTimeout(() => {
                    this.isLost = true
                    this.show()
                }, LOST_AFTER_MS)

                await new Promise((resolve) => setTimeout(resolve, RETRY_MS))
                const health = await readHealth()
                if (health === "ok") {
                    goToLogin()
                    return
                }
                if (health === "starting") {
                    // The feed ends as the app starts, and its last message may have been missed
                    this.receive({ ...status, state: "starting" })
                } else if (health) {
                    htmx.trigger(page, "reconnect")
                    return
                }
            }
        },

        async copyBackupCommand() {
            const isCopied = await copyCommand(this.$refs.backupCommand)
            this.copyLabel = isCopied ? "Copied" : "Copy failed"
            this.announcement = isCopied
                ? "Command copied"
                : "Copy failed. Copy the selected command manually."
            setTimeout(() => {
                this.copyLabel = "Copy"
            }, 2000)
        },
    }
}

/** The status that the health check gives, or null if Altitude does not answer */
async function readHealth() {
    try {
        const { data } = await http.get("/api/health", {
            timeout: HEALTH_TIMEOUT_MS,
            isUnasked: true,
        })
        return data?.status ?? null
    } catch {
        return null
    }
}

Alpine.data("migrationPage", migrationPage)
Alpine.start()
