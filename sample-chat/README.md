# BindX Sample Chat

Minimal reference consumer app demonstrating text & vision chat with `BindXClient` and `:sdk-ui`.

It demonstrates:
1. Connecting to the BindX daemon via `rememberBindXConnection(setOf(Modality.TEXT_LLM, Modality.VISION))`.
2. Picking a model from `client.getAvailableModels(...)` and tracking a session with `BindXClient.newSessionId()`.
3. Attaching images with `ImageFrameLoader` + `FrameMemoryHelper.writeFrames(...)` for `Modality.VISION` turns.
4. Reading `InferenceEvent.ContextTokens` for a live context gauge and compacting the conversation into a summary anchor.
