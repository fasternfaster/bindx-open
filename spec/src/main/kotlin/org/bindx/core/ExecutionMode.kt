package org.bindx.core

object ExecutionMode {
    const val INTERACTIVE = "INTERACTIVE"
    const val BACKGROUND_BATCH = "BACKGROUND_BATCH"

    /**
     * Load the named model and return. The load call carries no prompt, and the Hub writes no Inspector row.
     * A text load leaves the weights resident. Speech-in on that same model also builds its
     * audio encoder. Speech-out opens the voice session. A GGUF that speaks builds its speech
     * graph from an internal phrase that is not the caller's prompt and is not recorded.
     */
    const val PRELOAD = "PRELOAD"
}
