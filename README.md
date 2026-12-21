# VideoASCII

A native Android app that turns an ordinary video into animated ASCII / character art and exports the result as MP4.

## What it does

- Pick a video using Android's document picker.
- Convert every video frame into a character grid (not just a still image).
- Export at source size, 1080p, 1440p or 4K UHD.
- Adjust character density from 80 to 900 columns.
- Choose white glyphs on black or glyphs tinted with the source video colours.
- Preserve the source audio.
- Save the finished MP4 to **Movies/VideoASCII** and share it from the app.
- Process everything locally; no video upload or AI API is involved.

## Implementation

This is a native Kotlin Android app. The rendering path is:

1. Android Media3 Transformer reads and decodes the input video.
2. Media3's OpenGL ES frame pipeline applies `AsciiArtEffect` to every frame.
3. The fragment shader samples brightness inside each character cell and selects a glyph from an anti-aliased monospace glyph atlas.
4. Media3 encodes and muxes the resulting frames as MP4 using Android's video encoder.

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

Higher character-column counts increase fine detail but also increase GPU work. A 4K export with a very dense grid can be slow and warm up a phone or tablet; keep the device cool and allow enough free storage.

## Project layout

- `app/src/main/java/com/partha/videoascii/MainActivity.kt` — picker, UI, export and gallery save.
- `app/src/main/java/com/partha/videoascii/AsciiArtEffect.kt` — Media3 custom GPU effect and glyph-atlas texture.
- `app/src/main/res/raw/` — OpenGL ES shaders.
- `.github/workflows/android.yml` — APK build.

## Current scope

This first implementation targets Android 10+ (API 29+) and AVC/H.264 MP4 export. It is a standalone app and does not modify HomeHost.
