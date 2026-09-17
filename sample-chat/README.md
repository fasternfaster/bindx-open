# BindX Sample Chat (Placeholder)

This module will contain the lightweight, open-source reference chat application (<200 lines of Jetpack Compose).

It will demonstrate:
1. Connecting to the on-device BindX Model Binder via BindXClient.connect().
2. Inspecting available models via client.getAvailableModels().
3. Streaming prompt completions via client.prompt(text).collect { token -> ... }.
