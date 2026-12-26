const SEEK_OFFSET_SECONDS = 10
const ACTIONS = [
    "play",
    "pause",
    "seekto",
    "seekbackward",
    "seekforward",
    "previoustrack",
    "nexttrack",
]

let positionUpdates = null

export function unloadVideo(videoEl) {
    videoEl.pause()
    // Paused with its source, a video keeps the browser's media overlay, whose
    // play button would resume it.
    videoEl.removeAttribute("src")
    videoEl.load()
}

export function describeInMediaSession({
    videoEl,
    title,
    artworkUrl,
    play,
    previous,
    next,
}) {
    if (!("mediaSession" in navigator)) {
        return
    }

    clearMediaSession()
    navigator.mediaSession.metadata = new MediaMetadata({
        title,
        artwork: [{ src: artworkUrl }],
    })
    setActionHandlers({
        play,
        pause: () => videoEl.pause(),
        seekto: ({ seekTime }) => (videoEl.currentTime = seekTime),
        seekbackward: ({ seekOffset = SEEK_OFFSET_SECONDS }) =>
            (videoEl.currentTime = Math.max(
                videoEl.currentTime - seekOffset,
                0,
            )),
        seekforward: ({ seekOffset = SEEK_OFFSET_SECONDS }) =>
            (videoEl.currentTime = Math.min(
                videoEl.currentTime + seekOffset,
                videoEl.duration,
            )),
        previoustrack: previous,
        nexttrack: next,
    })

    positionUpdates = new AbortController()
    videoEl.addEventListener("timeupdate", () => updatePositionState(videoEl), {
        signal: positionUpdates.signal,
    })
}

export function clearMediaSession() {
    if (!("mediaSession" in navigator)) {
        return
    }

    positionUpdates?.abort()
    positionUpdates = null
    navigator.mediaSession.metadata = null
    setActionHandlers({})
    navigator.mediaSession.setPositionState()
}

function setActionHandlers(handlers) {
    for (const action of ACTIONS) {
        try {
            navigator.mediaSession.setActionHandler(
                action,
                handlers[action] ?? null,
            )
        } catch {
            console.debug(`Media Session action "${action}" is not supported`)
        }
    }
}

function updatePositionState(videoEl) {
    if (Number.isFinite(videoEl.duration)) {
        navigator.mediaSession.setPositionState({
            duration: videoEl.duration,
            playbackRate: videoEl.playbackRate,
            position: Math.min(videoEl.currentTime, videoEl.duration),
        })
    }
}
