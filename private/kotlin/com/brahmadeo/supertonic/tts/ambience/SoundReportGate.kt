package com.brahmadeo.supertonic.tts.ambience

/** onTimeout, onDestroy and the worker share one service instance. The first terminal result wins. */
internal class SoundReportGate {
    private var finished = false

    @Synchronized fun send(running: Boolean, publish: () -> Unit) {
        if (finished) return
        if (!running) finished = true
        publish()
    }
}
