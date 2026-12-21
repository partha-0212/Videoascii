# VideoASCII

A native Android app that turns an ordinary video into animated ASCII / character art and exports the result as MP4.

## What it does

- Pick a video using Android's document picker.
- Convert every video frame into a character grid (not just a still image).
- Export at source size, 1080p, 1440p or 4K UHD.
- Adjust character density from 80 to 900 columns; the recommended value is source-aware (about 22% of display width) so low-resolution clips are not oversampled.
- Choose white glyphs on black or glyphs tinted with the source video colours.
- Preserve the source audio.
- Save the finished MP4 to **Movies/VideoASCII** and share it from the app.
- Process everything locally; no video upload or AI API is involved.

## Implementation

This is a native Kotlin Android app. The rendering path is:

1. Android Media3 Transformer reads and decodes the input video.
2. Media3's OpenGL ES frame pipeline applies `AsciiArtEffect` to every frame.
3. The app samples several frames once to estimate clip-wide black/white points, keeping contrast stable throughout playback.
5. The fragment shader averages each character cell and selects a glyph from an anti-aliased monospace glyph atlas whose characters are sorted by measured ink coverage. Because the output is white glyphs on black, brighter source pixels map to denser glyphs (the opposite polarity from dark text on a white page).
6. Media3 encodes and muxes the resulting frames as MP4 using Android's video encoder.

The shader runs on the GPU and does not create a full-resolution Bitmap for every frame. Media3 Transformer uses Android `MediaCodec` for hardware video decoding/encoding and supports custom OpenGL effects.

## Build

Open this repository in Android Studio and run the `app` configuration.

Or, with Android SDK installed:

```bash
gradle assembleDebug
```

The APK is written to:

```
app/build/outputs/apk/debug/app-debug.apk
```

Every push to `main` triggers **Android APK** in GitHub Actions. The workflow uploads an installable `videoascii-debug-apk` artifact.

## Resolution notes

4K UHD is the highest built-in preset. Actual export size is constrained by the device's GPU texture limit, available memory and hardware encoder capabilities. Selecting **Maximum supported** checks the device's hardware AVC encoder and chooses the highest tested 16:9-equivalent size up to 4K. Media3/device codec fallback may still lower the dimensions if the selected size or frame rate is not supported.

Higher character-column counts only help when the source contains enough pixels to support them. The app recommends about 22% of the display width and caps the grid at roughly half the source width (up to 900 columns). For the supplied 544-pixel-wide portrait test clip, that means about 120 columns by default. The same calculation works for landscape clips because the rows are derived from the corrected display aspect ratio and actual glyph-cell shape. A 4K export enlarges the character cells cleanly, but cannot invent detail absent from the input. Very dense 4K exports can still be slow and warm up a phone or tablet; keep the device cool and allow enough free storage.

## Project layout

- `app/src/main/java/com/partha/videoascii/MainActivity.kt` — picker, UI, export and gallery save.
- `app/src/main/java/com/partha/videoascii/AsciiArtEffect.kt` — Media3 custom GPU effect and glyph-atlas texture.
- `app/src/main/res/raw/` — OpenGL ES shaders.
- `.github/workflows/android.yml` — APK build.

## Current scope

This first implementation targets Android 10+ (API 29+) and AVC/H.264 MP4 export. It is a standalone app and does not modify HomeHost.
