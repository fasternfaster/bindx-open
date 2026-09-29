# Status chrome prototype (voxel morph)

Interactive design reference for BindX Hub **model-status chrome**.

## Open the HTML demo

Open [`pixel_morph_transition.html`](./pixel_morph_transition.html) in a desktop browser (Chrome / Edge / Firefox). No build step.

The page is a full-screen lab for the seven model lifecycle states (IDLE through SWAPPING) with knobs for cycle speed, chaos, voxel resolution, disintegration mode, swap layout, trails, and per-state effects (orbital spinner, laser sweep, compile flicker).

## Kotlin port

The Compose/Android port lives in **bindx-platform**:

`bindx-ui/.../components/StatusChromePrototype.kt` (+ `VoxelMorphEngine.kt`)

Entry in the Hub app: **Tune** (settings) -> **Model status chrome prototype**.

## Later reuse

This folder may later feed the BindX website or GitHub Pages as a public interactive reference. Keep the HTML self-contained (CDN Tailwind is fine for the lab).
