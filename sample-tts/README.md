# BindX Sample TTS

Minimal reference consumer app demonstrating text-to-speech with `BindXClient` and `:sdk-ui`.

It demonstrates:
1. Connecting with `Modality.TTS` and picking a TTS model + voice (`VoiceNames`).
2. Reusing Model Manager's sample phrases (`TtsSamplePhrases`) and text normalization rules (`TtsOptionsContent`, `SpeechTextSanitizer`).
3. Streaming base64 WAV chunks via `client.streamEvents(...)` into `StreamingWavPlayer`.
4. Replaying the synthesized WAV clip with `PlaygroundAudioPlayerCard`.
