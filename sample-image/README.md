# BindX Sample Image Gen

Minimal reference consumer app demonstrating on-device image generation with `BindXClient` and `:sdk-ui`.

It demonstrates:
1. Connecting with `Modality.TEXT_TO_IMAGE` and picking a diffusion model.
2. Using `ImagePlaygroundDefaults` for model-specific default steps/CFG and parameter building.
3. Calling `client.generateImage(...)` and handling `StatusUpdate`, `DiffusionStep`, `PreviewFrame`, and `ImageReady`.
