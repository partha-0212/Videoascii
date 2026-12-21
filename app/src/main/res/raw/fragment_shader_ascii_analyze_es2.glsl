#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uFeatureLut;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uFeatureScale0;
uniform float uFeatureScale1;
uniform float uFeatureScale2;
uniform float uFeatureScale3;
uniform float uFeatureScale4;
uniform float uFeatureScale5;
uniform float uBlackPoint;
uniform float uWhitePoint;
uniform float uMode;
uniform float uRotateGridForDisplay;

varying vec2 vTexSamplingCoord;

vec2 gridToFrameUv(vec2 gridUv) {
    if (uRotateGridForDisplay > 0.5) {
        return vec2(gridUv.y, 1.0 - gridUv.x);
    }
    return gridUv;
}

float normalizedLuminance(vec2 gridUv) {
    vec2 frameUv = clamp(gridToFrameUv(gridUv), vec2(0.001), vec2(0.999));
    vec3 rgb = texture2D(uTexSampler, frameUv).rgb;
    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    return clamp(
        (luma - uBlackPoint) / max(0.04, uWhitePoint - uBlackPoint),
        0.0,
        1.0
    );
}

float sampleRegion(vec2 center, vec2 cellSize) {
    vec2 rx = vec2(cellSize.x * 0.107, 0.0);
    vec2 ry = vec2(0.0, cellSize.y * 0.104);
    vec2 rd = vec2(cellSize.x * 0.075, cellSize.y * 0.073);

    float value = normalizedLuminance(center);
    value += normalizedLuminance(center - rx);
    value += normalizedLuminance(center + rx);
    value += normalizedLuminance(center - ry);
    value += normalizedLuminance(center + ry);
    value += normalizedLuminance(center - rd);
    value += normalizedLuminance(center + vec2(rd.x, -rd.y));
    value += normalizedLuminance(center + vec2(-rd.x, rd.y));
    value += normalizedLuminance(center + rd);
    return value * (1.0 / 9.0);
}

float quantizeFeature(float value, float dither) {
    return floor(clamp(value + dither, 0.0, 1.0) * 4.0 + 0.5);
}

void main() {
    // This pass renders directly into a gridWidth × gridHeight target, so
    // its fragment coordinates are already in display-grid orientation.
    // Only source sampling needs to be rotated back to the decoder buffer.
    vec2 gridUv = vTexSamplingCoord;
    vec2 grid = vec2(uCellColumns, uCellRows);
    vec2 cellPosition = floor(gridUv * grid);
    vec2 cellSize = 1.0 / grid;
    vec2 cellOrigin = cellPosition / grid;

    // Six independent samples capture left/right, top/bottom and diagonal structure.
    // Staggered sampling points follow the glyph's real visual footprint and
    // capture diagonal/centre strokes with fewer samples than a dense grid.
    vec2 p0 = cellOrigin + cellSize * vec2(0.22, 0.32);
    vec2 p1 = cellOrigin + cellSize * vec2(0.50, 0.22);
    vec2 p2 = cellOrigin + cellSize * vec2(0.78, 0.32);
    vec2 p3 = cellOrigin + cellSize * vec2(0.22, 0.68);
    vec2 p4 = cellOrigin + cellSize * vec2(0.50, 0.78);
    vec2 p5 = cellOrigin + cellSize * vec2(0.78, 0.68);

    // Match the same nine-point circular footprint used to measure every glyph.
    float f0 = sampleRegion(p0, cellSize);
    float f1 = sampleRegion(p1, cellSize);
    float f2 = sampleRegion(p2, cellSize);
    float f3 = sampleRegion(p3, cellSize);
    float f4 = sampleRegion(p4, cellSize);
    float f5 = sampleRegion(p5, cellSize);

    // Strong contour mode uses external samples beyond the cell boundaries.
    // They make a boundary crossing the character cell more directional.
    if (uMode > 0.5 && uMode < 1.5) {
        float c0 = normalizedLuminance(p0 + cellSize * vec2(-0.48, -0.22));
        float c1 = normalizedLuminance(p1 + cellSize * vec2(0.00, -0.52));
        float c2 = normalizedLuminance(p2 + cellSize * vec2(0.48, -0.22));
        float c3 = normalizedLuminance(p3 + cellSize * vec2(-0.48, 0.22));
        float c4 = normalizedLuminance(p4 + cellSize * vec2(0.00, 0.52));
        float c5 = normalizedLuminance(p5 + cellSize * vec2(0.48, 0.22));
        // Directional contrast normalization: compare the sample inside the
        // cell against its paired external context. The shared maximum keeps
        // the brighter side anchored while the power curve strengthens shape.
        float m0 = max(max(f0, c0), 0.001);
        float m1 = max(max(f1, c1), 0.001);
        float m2 = max(max(f2, c2), 0.001);
        float m3 = max(max(f3, c3), 0.001);
        float m4 = max(max(f4, c4), 0.001);
        float m5 = max(max(f5, c5), 0.001);
        f0 = m0 * pow(f0 / m0, 1.42);
        f1 = m1 * pow(f1 / m1, 1.42);
        f2 = m2 * pow(f2 / m2, 1.42);
        f3 = m3 * pow(f3 / m3, 1.42);
        f4 = m4 * pow(f4 / m4, 1.42);
        f5 = m5 * pow(f5 / m5, 1.42);
    }

    float meanLuma = (f0 + f1 + f2 + f3 + f4 + f5) * (1.0 / 6.0);
    if (uMode > 1.5) {
        float classicGlyph = floor(meanLuma * (uCharCount - 1.0) + 0.5);
        gl_FragColor = vec4(classicGlyph / 255.0, 0.0, 0.0, 1.0);
        return;
    }

    // Global vector contrast: preserve the cell's strongest feature, then
    // spread weaker features away from the mean without normalizing each
    // dimension independently (that would amplify noise in flat areas).
    float vectorMax = max(max(max(f0, f1), max(f2, f3)), max(f4, f5));
    float vectorExponent = uMode < 0.5 ? 1.10 : 1.24;
    float safeMax = max(vectorMax, 0.025);
    f0 = safeMax * pow(clamp(f0 / safeMax, 0.0, 1.0), vectorExponent);
    f1 = safeMax * pow(clamp(f1 / safeMax, 0.0, 1.0), vectorExponent);
    f2 = safeMax * pow(clamp(f2 / safeMax, 0.0, 1.0), vectorExponent);
    f3 = safeMax * pow(clamp(f3 / safeMax, 0.0, 1.0), vectorExponent);
    f4 = safeMax * pow(clamp(f4 / safeMax, 0.0, 1.0), vectorExponent);
    f5 = safeMax * pow(clamp(f5 / safeMax, 0.0, 1.0), vectorExponent);

    // Cell-position-anchored dither remains stable across adjacent video frames.
    float stableNoise = fract(
        (cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029) * 17.0
    );
    float dither = (stableNoise - 0.5) * 0.045;

    // Glyph vectors were normalized independently on each axis during
    // codebook construction. Apply exactly the same scales to the image vector
    // before quantization; otherwise a nearest-neighbour lookup compares
    // incompatible coordinate systems and collapses toward a few dense glyphs.
    float q0 = quantizeFeature(f0 / max(uFeatureScale0, 0.015), dither);
    float q1 = quantizeFeature(f1 / max(uFeatureScale1, 0.015), dither);
    float q2 = quantizeFeature(f2 / max(uFeatureScale2, 0.015), dither);
    float q3 = quantizeFeature(f3 / max(uFeatureScale3, 0.015), dither);
    float q4 = quantizeFeature(f4 / max(uFeatureScale4, 0.015), dither);
    float q5 = quantizeFeature(f5 / max(uFeatureScale5, 0.015), dither);
    float lutIndex = (((((q0 * 5.0 + q1) * 5.0 + q2) * 5.0 + q3) * 5.0 + q4) * 5.0 + q5);
    float lutY = floor(lutIndex / 125.0);
    float lutX = lutIndex - lutY * 125.0;
    vec2 lutUv = (vec2(lutX, lutY) + vec2(0.5)) / 125.0;
    float encodedGlyph = texture2D(uFeatureLut, lutUv).r;
    float glyphIndex = floor(encodedGlyph * (uCharCount - 1.0) + 0.5);

    // Store the selected glyph as an 8-bit normalized index.
    gl_FragColor = vec4(glyphIndex / 255.0, 0.0, 0.0, 1.0);
}
