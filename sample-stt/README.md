# BindX Sample STT

Minimal reference consumer app demonstrating speech-to-text with `BindXClient` and `:sdk-ui`.

It demonstrates:
1. Connecting with `Modality.STT` and picking an STT model.
2. Switching between **Batch** (snippet recording via `MicAudioRecorder`), **File** (decoding via `AudioDecoder`), and **Stream** (live 16 kHz PCM via `client.streamAudioEvents(...)`).
3. Handling >64 KB WAV data URIs with `TextPipeHelper.createPipedRequest(...)`.
