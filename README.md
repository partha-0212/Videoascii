# VideoASCII

A native Android app that converts ordinary videos into animated character art and exports the result as MP4.

## What it does

- Pick a video using Android's document picker.
- Convert every decoded frame into character art.
- Export at source size, 1080p, 1440p or 4K UHD.
- Adjust character density from 80 to 900 columns, with a source-aware recommendation. The default is 18% of display width to preserve feature structure in smaller clips.
- Choose between **Shape-aware glyph matching**, **Contour emphasis**, **Classic density ramp**, and **Braille microdots** (eight independent dot samples per character).
- Choose white glyphs on black or glyphs tinted with the source video's colours.
- Optionally stabilize glyph choices across consecutive frames to reduce shimmer, with scene-cut bypass.
- Preserve the source audio.
- Save the finished MP4 to **Movies/VideoASCII** and share it from the app.
- Process everything locally; no video upload or AI API is involved.

## Rendering architecture

This is a native Kotlin Android app. The renderer is a two-pass OpenGL ES pipeline:

1. Android Media3 Transformer decodes the input video and applies the requested output presentation size.
2. The first GPU pass runs at character-grid resolution. It samples six spatial regions inside each cell and compares them with a runtime-generated glyph codebook.
3. The codebook contains 5^6 (15,625) quantized six-dimensional signatures. It measures all 95 printable ASCII characters using the selected device font. Glyphs and video cells use matching nine-point circular sampling footprints. Each lookup returns the glyph whose measured shape most closely matches the sampled image structure.
4. In Contour emphasis mode, ten external context samples influence the six internal features, strengthening boundaries that cross character-cell edges.
5. In Braille mode, eight independent source samples select one of 256 dot patterns. A generated 16×16 atlas paints the eight dots directly, so this mode does not depend on system Unicode font coverage.
5. The first pass optionally blends the six-feature signature with a small amount of previous-frame history. Large feature changes bypass the blend to avoid smearing scene cuts or fast motion.
6. The analysis pass writes one compact glyph index and a packed two-byte feature signature per cell into a small RGBA texture.
7. The second GPU pass expands those glyph indices into anti-aliased glyphs or Braille dot patterns at the final video resolution.
8. Media3 encodes and muxes the output as MP4 while preserving the input audio.

The glyph atlas is rasterized once per export from Android's monospace font and measured at runtime. This means the matcher follows the glyph shapes actually used on the device. The video itself is never converted into a full-resolution Android Bitmap.

See [RENDERING_RESEARCH.md](RENDERING_RESEARCH.md) for the design research, trade-offs and references.

## Portrait and landscape handling

The source video's display aspect ratio is read separately from its encoded dimensions. The renderer compares that display ratio with the dimensions it receives from Media3 and rotates its internal character grid when the buffer is presented in the reciprocal orientation. This handles the common case where Media3 rotates portrait frames for a more widely supported landscape encoder and stores a rotation tag in the final MP4.

The app does not force direct portrait encoding: device hardware encoders have inconsistent portrait support. It prefers the more compatible encoding path and compensates in display-space rendering.

## Build

Open this repository in Android Studio and run the app configuration.

Or, with Android SDK installed:

```bash
gradle assembleDebug
```

The APK is written to:

```
app/build/outputs/apk/debug/app-debug.apk
```

Every push to main triggers **Android APK** in GitHub Actions. The workflow uploads an installable videoascii-debug-apk artifact.

## Resolution and quality notes

4K UHD is the highest built-in preset. Actual export size is constrained by the device's GPU texture limit, available memory and hardware encoder capabilities. Selecting Maximum supported checks the device's hardware AVC encoder using the source aspect ratio. Media3/device codec fallback may still lower dimensions or other settings when the requested output is not supported.

Higher character-column counts only help when the source contains enough pixels to support them. The app recommends about 18% of the display width and caps the grid at roughly half the source width (up to 900 columns). For a 544-pixel-wide portrait source, that is about 98 columns. A 4K export makes the selected glyphs larger and smoother, but cannot invent detail absent from the input.

Shape-aware matching does more work per character cell than a simple brightness ramp. The two-pass design keeps the expensive matching operation at grid resolution, while the full-resolution pass only paints the selected glyphs. Contour emphasis costs additional texture reads. Long 4K exports can still heat a phone or tablet; keep the device cool and allow enough free storage.

The app uses stable clip-wide black/white points, deterministic cell-anchored quantization noise, and optional timestamp-aware temporal feature stabilization. Previous-frame state is two bytes per character cell; it is not a retained video frame. A scene-change threshold disables smoothing when the local feature vector changes substantially.

## Project layout

- app/src/main/java/com/partha/videoascii/MainActivity.kt — picker, settings, export and gallery save.
- app/src/main/java/com/partha/videoascii/AsciiArtEffect.kt — glyph atlas, codebook, framebuffer and two-pass GPU renderer.
- app/src/main/java/com/partha/videoascii/ShapeCodebook.kt — six-dimensional codebook generator.
- app/src/main/java/com/partha/videoascii/RendererGeometry.kt — portrait/landscape display-space grid calculation.
- app/src/main/java/com/partha/videoascii/TemporalStabilityPolicy.kt — timestamp-aware previous-frame blend policy.
- app/src/main/java/com/partha/videoascii/BrailleDotLayout.kt — tested Unicode Braille dot ordering and 256-pattern range.
- app/src/main/res/raw/ — OpenGL ES shaders.
- app/src/test/ — shape codebook and orientation geometry tests.
- RENDERING_RESEARCH.md — research and algorithm decisions.
- .github/workflows/android.yml — APK build.

## Current scope

Android 10+ (API 29+) and AVC/H.264 MP4 export. This is a standalone app and does not modify HomeHost.
