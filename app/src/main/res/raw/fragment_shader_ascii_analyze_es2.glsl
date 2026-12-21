#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uFeatureLut;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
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

    // Ten external context samples surround the cell. Their values are
    // shared across nearby internal regions, so a strong edge can influence
    // more than one glyph feature instead of producing a one-cell staircase.
    vec2 e0 = cellOrigin + cellSize * vec2(0.10, -0.30);
    vec2 e1 = cellOrigin + cellSize * vec2(0.50, -0.30);
    vec2 e2 = cellOrigin + cellSize * vec2(0.90, -0.30);
    vec2 e3 = cellOrigin + cellSize * vec2(-0.30, 0.35);
    vec2 e4 = cellOrigin + cellSize * vec2(1.30, 0.35);
    vec2 e5 = cellOrigin + cellSize * vec2(-0.30, 0.78);
    vec2 e6 = cellOrigin + cellSize * vec2(1.30, 0.78);
    vec2 e7 = cellOrigin + cellSize * vec2(-0.10, 1.30);
    vec2 e8 = cellOrigin + cellSize * vec2(0.38, 1.30);
    vec2 e9 = cellOrigin + cellSize * vec2(0.78, 1.30);

    float external0 = sampleRegion(e0, cellSize);
    float external1 = sampleRegion(e1, cellSize);
    float external2 = sampleRegion(e2, cellSize);
    float external3 = sampleRegion(e3, cellSize);
    float external4 = sampleRegion(e4, cellSize);
    float external5 = sampleRegion(e5, cellSize);
    float external6 = sampleRegion(e6, cellSize);
    float external7 = sampleRegion(e7, cellSize);
    float external8 = sampleRegion(e8, cellSize);
    float external9 = sampleRegion(e9, cellSize);

    float meanLuma = (f0 + f1 + f2 + f3 + f4 + f5) * (1.0 / 6.0);
    if (uMode > 1.5) {
        float classicGlyph = floor(meanLuma * (uCharCount - 1.0) + 0.5);
        gl_FragColor = vec4(classicGlyph / 255.0, 0.0, 0.0, 1.0);
        return;
    }

    // Global contrast enhancement: divide every feature by the strongest
    // internal feature, apply an exponent, then restore the original range.
    // Uniform vectors are largely unchanged; boundaries are made more legible.
    float globalMax = max(max(max(f0, f1), max(f2, f3)), max(f4, f5));
    float safeGlobalMax = max(globalMax, 0.02);
    float globalExponent = uMode < 0.5 ? 1.55 : 1.70;
    f0 = safeGlobalMax * pow(clamp(f0 / safeGlobalMax, 0.0, 1.0), globalExponent);
    f1 = safeGlobalMax * pow(clamp(f1 / safeGlobalMax, 0.0, 1.0), globalExponent);
    f2 = safeGlobalMax * pow(clamp(f2 / safeGlobalMax, 0.0, 1.0), globalExponent);
    f3 = safeGlobalMax * pow(clamp(f3 / safeGlobalMax, 0.0, 1.0), globalExponent);
    f4 = safeGlobalMax * pow(clamp(f4 / safeGlobalMax, 0.0, 1.0), globalExponent);
    f5 = safeGlobalMax * pow(clamp(f5 / safeGlobalMax, 0.0, 1.0), globalExponent);

    if (uMode > 0.5 && uMode < 1.5) {
        // Widened directional contrast. External circles influence multiple
        // internal regions, following the 6-to-10 neighborhood map.
        float m0 = max(max(max(max(f0, external0), external1), external2), external4);
        float m1 = max(max(max(max(f1, external0), external1), external3), external5);
        float m2 = max(max(max(f2, external2), external4), external6);
        float m3 = max(max(max(f3, external3), external5), external7);
        float m4 = max(max(max(max(f4, external4), external6), external8), external9);
        float m5 = max(max(max(max(f5, external5), external7), external8), external9);
        const float directionalExponent = 1.55;
        f0 = m0 * pow(f0 / max(m0, 0.001), directionalExponent);
        f1 = m1 * pow(f1 / max(m1, 0.001), directionalExponent);
        f2 = m2 * pow(f2 / max(m2, 0.001), directionalExponent);
        f3 = m3 * pow(f3 / max(m3, 0.001), directionalExponent);
        f4 = m4 * pow(f4 / max(m4, 0.001), directionalExponent);
        f5 = m5 * pow(f5 / max(m5, 0.001), directionalExponent);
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

    // Normalize only the glyph shape vectors when building the codebook.
    // Keep the source sampling vector in its natural [0,1] luminance domain,
    // matching the reference algorithm's shape-space lookup.
    float q0 = quantizeFeature(f0, dither);
    float q1 = quantizeFeature(f1, dither);
    float q2 = quantizeFeature(f2, dither);
    float q3 = quantizeFeature(f3, dither);
    float q4 = quantizeFeature(f4, dither);
    float q5 = quantizeFeature(f5, dither);
    float lutIndex = (((((q0 * 5.0 + q1) * 5.0 + q2) * 5.0 + q3) * 5.0 + q4) * 5.0 + q5);
    float lutY = floor(lutIndex / 125.0);
    float lutX = lutIndex - lutY * 125.0;
    vec2 lutUv = (vec2(lutX, lutY) + vec2(0.5)) / 125.0;
    float encodedGlyph = texture2D(uFeatureLut, lutUv).r;
    float glyphIndex = floor(encodedGlyph * (uCharCount - 1.0) + 0.5);

    // Store the selected glyph as an 8-bit normalized index.
    gl_FragColor = vec4(glyphIndex / 255.0, 0.0, 0.0, 1.0);
}
