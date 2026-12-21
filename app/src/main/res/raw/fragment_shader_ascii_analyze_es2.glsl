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

    // Strong contour mode uses external samples beyond the cell boundaries.
    // They make a boundary crossing the character cell more directional.
    if (uMode > 0.5 && uMode < 1.5) {
        float c0 = normalizedLuminance(p0 + cellSize * vec2(-0.48, -0.22));
        float c1 = normalizedLuminance(p1 + cellSize * vec2(0.00, -0.52));
        float c2 = normalizedLuminance(p2 + cellSize * vec2(0.48, -0.22));
        float c3 = normalizedLuminance(p3 + cellSize * vec2(-0.48, 0.22));
        float c4 = normalizedLuminance(p4 + cellSize * vec2(0.00, 0.52));
        float c5 = normalizedLuminance(p5 + cellSize * vec2(0.48, 0.22));
        f0 = clamp(f0 + (f0 - c0) * 0.72, 0.0, 1.0);
        f1 = clamp(f1 + (f1 - c1) * 0.72, 0.0, 1.0);
        f2 = clamp(f2 + (f2 - c2) * 0.72, 0.0, 1.0);
        f3 = clamp(f3 + (f3 - c3) * 0.72, 0.0, 1.0);
        f4 = clamp(f4 + (f4 - c4) * 0.72, 0.0, 1.0);
        f5 = clamp(f5 + (f5 - c5) * 0.72, 0.0, 1.0);
    }

    float meanLuma = (f0 + f1 + f2 + f3 + f4 + f5) * (1.0 / 6.0);
    if (uMode > 1.5) {
        float classicGlyph = floor(meanLuma * (uCharCount - 1.0) + 0.5);
        gl_FragColor = vec4(classicGlyph / 255.0, 0.0, 0.0, 1.0);
        return;
    }

    float edgeGain = uMode < 0.5 ? 1.16 : 1.48;
    f0 = clamp(meanLuma + (f0 - meanLuma) * edgeGain, 0.0, 1.0);
    f1 = clamp(meanLuma + (f1 - meanLuma) * edgeGain, 0.0, 1.0);
    f2 = clamp(meanLuma + (f2 - meanLuma) * edgeGain, 0.0, 1.0);
    f3 = clamp(meanLuma + (f3 - meanLuma) * edgeGain, 0.0, 1.0);
    f4 = clamp(meanLuma + (f4 - meanLuma) * edgeGain, 0.0, 1.0);
    f5 = clamp(meanLuma + (f5 - meanLuma) * edgeGain, 0.0, 1.0);

    // Cell-position-anchored dither remains stable across adjacent video frames.
    float stableNoise = fract(
        (cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029) * 17.0
    );
    float dither = (stableNoise - 0.5) * 0.045;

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
