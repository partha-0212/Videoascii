# VideoASCII Rendering Research and Engineering Notes

This document records the rendering approaches studied and how the Android implementation applies them. The goal is not merely to make a low-resolution brightness map look large; it is to make the selected character's shape reconstruct the local image structure.

## Findings from high-quality renderers

### 1. Shape vectors instead of one brightness value

Alex Harri's article, [ASCII characters are not pixels: a deep dive into ASCII rendering](https://alexharri.com/blog/ascii-rendering) (17 January 2026), identifies the main weakness of conventional ASCII conversion: averaging an entire cell to one brightness value treats the character as a pixel and discards its internal geometry.

The article represents each glyph as a multi-dimensional vector of ink coverage measured at spatial sample regions. It demonstrates a six-dimensional arrangement that distinguishes top/bottom, left/right and diagonal structure. The input image is sampled at the same positions, and a nearest-neighbour search chooses the glyph with the closest vector. The article also normalizes each vector dimension independently so a weak but informative feature is not overwhelmed by another feature.

Applied in VideoASCII: each glyph is rasterized using the device's monospace font, measured over six spatial regions, density-sorted, normalized per dimension, and indexed in a 5-level-per-dimension codebook. That produces 5^6 = 15,625 possible quantized signatures. A compact 125 × 125 lookup texture stores the best glyph index for every signature.

This is generated once per export. Video frames do not perform a CPU nearest-neighbour search.

### 2. Directional and external-context contrast

The same article shows that even a good shape vector can blur boundaries between adjacent regions. It compares the six samples inside a cell with nearby samples outside that cell, then strengthens differences in the sampling vector. This helps characters follow boundaries instead of averaging them away.

Applied in VideoASCII: the optional Contour emphasis mode samples ten circular context locations outside the cell. A shared context sample can affect multiple internal features; each feature is normalized against its maximum internal/external value and passed through a contrast exponent. It costs ten additional region samples per cell, so it is optional rather than the default.

### 3. Edge-aware symbol selection

The edgecii-art project (https://github.com/incend1um3/edgecii-art) describes a complementary technique: compute Sobel gradients, form structure tensors over cell quadrants, measure edge coherence and orientation, then use line/junction characters where the local image contains a coherent contour. Its examples include directional marks and junction-like symbols, rather than relying exclusively on a darkness ramp.

Applied in VideoASCII: the glyph candidate set includes directional and junction-like characters such as /, backslash, |, -, T, L and X. Their shapes are measured in the same codebook and can be selected when their six-region pattern best matches the source. This implementation does not copy the repository's GPL-3.0 source code; it independently implements the general image-analysis ideas.

A future dedicated structure-tensor pass could make edge orientation an explicit extra feature rather than leaving the decision entirely to glyph-shape distance.

### 4. Perceptual glyph matching and SSIM

The 2015 paper by Markus, Fratarcangeli, Pandzic and Ahlberg, [Fast Rendering of Image Mosaics and ASCII Art](https://onlinelibrary.wiley.com/doi/10.1111/cgf.12597), explores glyph selection as a perceptual image-matching problem, including a decision-tree approach using structural similarity. This is a useful next step beyond pure density matching.

Current trade-off: six-region vectors provide a compact codebook that is inexpensive to query on a GPU. A more expensive SSIM or learned classifier could become an optional high-quality offline analysis mode, but it should be benchmarked against the current method before replacing it.

### 5. Dithering and temporal stability

Error-diffusion and blue-noise methods are widely used in halftoning to represent continuous tones with discrete marks. They can reduce visible bands and regular patterns, but naive frame-by-frame random dithering creates sparkle and flicker in video.

Applied in VideoASCII: quantization uses a small deterministic cell-position-anchored perturbation. It is stable in output coordinates, so the same cell does not receive a new random threshold every frame. Clip-wide black/white points are also estimated before export and held constant for the entire clip.

Applied in VideoASCII: an optional, timestamp-aware EMA blends the six current quantized features with the previous frame's stored six-feature signature before the next glyph lookup. Two channels store the packed base-5 signature per cell; no full-resolution frame is retained. The blend is mild (about 0.23 previous-frame contribution at 30 fps), invalid timestamp gaps disable it, and a large average feature change bypasses it to avoid scene-cut ghosting. The history texture is refreshed once per frame on the GPU.

### 6. Braille microdot rendering

Braille is a separate representation rather than an ASCII glyph substitute. Each character cell samples eight positions in a 2×4 layout and sets the corresponding Unicode Braille Pattern bits. This gives a compact cell eight independently controlled marks. VideoASCII does not rely on installed Unicode font coverage: it builds a 16×16 atlas of all 256 Braille patterns by drawing anti-aliased dots directly. The selected pattern index is then expanded in the second GPU pass. This mode can preserve fine local texture differently from shape-matched ASCII, though it still cannot invent source detail.

## Current rendering pipeline

1. Media3 decodes the input video.
2. The frame enters a GPU analysis pass at character-grid resolution.
3. Six spatial brightness features are sampled for every cell. Contour mode also samples external context around the cell.
4. Features are quantized into a base-5 six-dimensional address and looked up in the 125 × 125 glyph codebook texture.
5. Optional temporal stabilization reads the previous cell signature, blends it into the current six-feature vector, and bypasses history when a scene cut or large local change is detected.
6. The analysis pass writes a glyph index plus the packed six-feature signature into a small RGBA framebuffer; the signature is copied to a compact history texture for the next frame.
7. A second GPU pass expands that glyph index into an anti-aliased glyph from a tiled atlas at the final output resolution.
8. Media3 encodes and muxes the frames into MP4 while retaining the input audio track.

The expensive shape matching happens once per character cell, not once per final output pixel. For example, a portrait frame with 120 columns has only about a hundred character rows; the 4K expansion pass paints the chosen shapes but does not repeat the codebook lookup millions of times.

## Portrait, landscape and rotation

Media3's Transformer normally prefers landscape encoder input. For a portrait transcode it can rotate the frame before sending it to the encoder and write rotation metadata into the output container. This preserves playback orientation, but a custom effect must not assume that the frame buffer's width/height always match the video's intended display orientation.

VideoASCII compares the actual effect input aspect ratio with the selected source's display aspect ratio. If they are reciprocal, it computes the character grid in display coordinates and maps source sampling back into buffer coordinates. The output texture size remains controlled by Media3.

Direct portrait encoding is intentionally not forced. Android hardware encoders differ in portrait support; reliability is more important than forcing a path that can fail on certain devices.

## Quality modes

- Braille microdots: eight independent dot samples mapped to all 256 2×4 Braille patterns. Dot atlas is generated directly, independent of system fonts.
- Shape-aware glyph matching: six-dimensional glyph selection with modest local contrast enhancement. Default.
- Contour emphasis: shape matching plus external-context samples and stronger contrast near boundaries. More GPU texture reads; useful for high-contrast faces, hair and object outlines.
- Classic density ramp: a simpler baseline that maps average cell lightness to the density-sorted glyph atlas. Useful for comparisons.

## Performance and limits

- The glyph atlas is rasterized once per export using Android's monospace font.
- The lookup texture is 125 × 125 bytes (about 15.3 KiB).
- The per-frame glyph-index target is only columns × rows pixels.
- The final output may be 1080p, 1440p or 4K, subject to the actual encoder and GPU capabilities.
- High output resolution increases export size and encoding cost; it cannot recreate detail that is absent from the original video.
- The device font may differ slightly across Android versions and manufacturers. Because the atlas is measured at runtime, the matcher follows the actual glyph shapes used for that export.

## References

- Alex Harri, [ASCII characters are not pixels: a deep dive into ASCII rendering](https://alexharri.com/blog/ascii-rendering), 17 January 2026.
- [edgecii-art: Fast Image/Video to ASCII Art with Coherent Contours](https://github.com/incend1um3/edgecii-art).
- Markus et al., [Fast Rendering of Image Mosaics and ASCII Art](https://onlinelibrary.wiley.com/doi/10.1111/cgf.12597), Computer Graphics Forum, 2015.
- [Chafa](https://hpjansson.org/chafa/), an image-to-symbol renderer with configurable symbol sets and color modes.
- AndroidX Media3, [Transformer](https://developer.android.com/reference/androidx/media3/transformer/Transformer) and [video transformations](https://developer.android.com/media/media3/transformer/transformations).
