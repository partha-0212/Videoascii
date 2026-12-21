#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uFeatureLut;
uniform sampler2D uPreviousStateTexture;

uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uBlackPoint;
uniform float uWhitePoint;
uniform float uMode;
uniform float uRotateGridForDisplay;
uniform float uHasPreviousFrame;
uniform float uTemporalWeight;
uniform float uSceneCutThreshold;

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

float packFeatures(float q0, float q1, float q2, float q3, float q4, float q5) {
    return (((((q0 * 5.0 + q1) * 5.0 + q2) * 5.0 + q3) * 5.0 + q4) * 5.0 + q5);
}

void main() {
    // This pass renders directly into the character-grid framebuffer. Source
    // samples are transformed back into the decoder's buffer coordinates.
    vec2 gridUv = vTexSamplingCoord;
    vec2 grid = vec2(uCellColumns, uCellRows);
    vec2 cellPosition = floor(gridUv * grid);
    vec2 cellSize = 1.0 / grid;
    vec2 cellOrigin = cellPosition / grid;

    // Six staggered internal sampling circles.
    vec2 p0 = cellOrigin + cellSize * vec2(0.22, 0.32);
    vec2 p1 = cellOrigin + cellSize * vec2(0.50, 0.22);
    vec2 p2 = cellOrigin + cellSize * vec2(0.78, 0.32);
    vec2 p3 = cellOrigin + cellSize * vec2(0.22, 0.68);
    vec2 p4 = cellOrigin + cellSize * vec2(0.50, 0.78);
    vec2 p5 = cellOrigin + cellSize * vec2(0.78, 0.68);

    float f0 = sampleRegion(p0, cellSize);
    float f1 = sampleRegion(p1, cellSize);
    float f2 = sampleRegion(p2, cellSize);
    float f3 = sampleRegion(p3, cellSize);
    float f4 = sampleRegion(p4, cellSize);
    float f5 = sampleRegion(p5, cellSize);

    float meanLuma = (f0 + f1 + f2 + f3 + f4 + f5) * (1.0 / 6.0);

    if (uMode > 2.5) {
        // Braille is a separate microdot renderer: 8 independently sampled
        // positions are mapped to the Unicode Braille Pattern bit order.
        // A cell-anchored stochastic threshold distributes midtones across dots
        // but stays fixed between frames, avoiding temporal sparkle.
        float b0 = normalizedLuminance(cellOrigin + cellSize * vec2(0.25, 0.125));
        float b1 = normalizedLuminance(cellOrigin + cellSize * vec2(0.25, 0.375));
        float b2 = normalizedLuminance(cellOrigin + cellSize * vec2(0.25, 0.625));
        float b3 = normalizedLuminance(cellOrigin + cellSize * vec2(0.75, 0.125));
        float b4 = normalizedLuminance(cellOrigin + cellSize * vec2(0.75, 0.375));
        float b5 = normalizedLuminance(cellOrigin + cellSize * vec2(0.75, 0.625));
        float b6 = normalizedLuminance(cellOrigin + cellSize * vec2(0.25, 0.875));
        float b7 = normalizedLuminance(cellOrigin + cellSize * vec2(0.75, 0.875));

        float n0 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 0.0) * 17.0);
        float n1 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 1.0) * 17.0);
        float n2 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 2.0) * 17.0);
        float n3 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 3.0) * 17.0);
        float n4 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 4.0) * 17.0);
        float n5 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 5.0) * 17.0);
        float n6 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 6.0) * 17.0);
        float n7 = fract((cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029 + 7.0) * 17.0);

        float brailleCode = 0.0;
        brailleCode += step(n0, b0) * 1.0;
        brailleCode += step(n1, b1) * 2.0;
        brailleCode += step(n2, b2) * 4.0;
        brailleCode += step(n3, b3) * 8.0;
        brailleCode += step(n4, b4) * 16.0;
        brailleCode += step(n5, b5) * 32.0;
        brailleCode += step(n6, b6) * 64.0;
        brailleCode += step(n7, b7) * 128.0;
        gl_FragColor = vec4(brailleCode / 255.0, 0.0, 0.0, 1.0);
        return;
    }

    float q0;
    float q1;
    float q2;
    float q3;
    float q4;
    float q5;

    if (uMode > 1.5 && uMode < 2.5) {
        // Classic mode keeps one density decision but still stores its feature
        // signature, allowing the next frame to use the same temporal state.
        float classicGlyph = floor(meanLuma * (uCharCount - 1.0) + 0.5);
        float q = floor(meanLuma * 4.0 + 0.5);
        q0 = q; q1 = q; q2 = q; q3 = q; q4 = q; q5 = q;
        float stateCode = packFeatures(q0, q1, q2, q3, q4, q5);
        gl_FragColor = vec4(
            classicGlyph / 255.0,
            mod(stateCode, 256.0) / 255.0,
            floor(stateCode / 256.0) / 255.0,
            1.0
        );
        return;
    }

    // Global contrast enhancement preserves the strongest feature while
    // expanding differences within the six-dimensional shape vector.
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
        // Ten external circles are shared across neighboring internal
        // features, spreading edge contrast beyond a single sampling point.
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

        // Each internal feature is influenced by the external circles that
        // can reach it. The local maximum anchors the light side while the
        // exponent darkens only the weaker side.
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

    // Temporal feature hysteresis happens before quantization. This lets
    // small brightness fluctuations settle near glyph thresholds without
    // locking the output to an old integer glyph ID.
    if (uHasPreviousFrame > 0.5) {
        vec4 previous = texture2D(uPreviousStateTexture, (cellPosition + 0.5) / grid);
        float previousCode = floor(previous.g * 255.0 + 0.5) +
            floor(previous.b * 255.0 + 0.5) * 256.0;

        float p5 = mod(previousCode, 5.0); previousCode = floor(previousCode / 5.0);
        float p4 = mod(previousCode, 5.0); previousCode = floor(previousCode / 5.0);
        float p3 = mod(previousCode, 5.0); previousCode = floor(previousCode / 5.0);
        float p2 = mod(previousCode, 5.0); previousCode = floor(previousCode / 5.0);
        float p1 = mod(previousCode, 5.0); previousCode = floor(previousCode / 5.0);
        float p0 = mod(previousCode, 5.0);

        float change = (
            abs(f0 - p0 * 0.25) + abs(f1 - p1 * 0.25) +
            abs(f2 - p2 * 0.25) + abs(f3 - p3 * 0.25) +
            abs(f4 - p4 * 0.25) + abs(f5 - p5 * 0.25)
        ) * (1.0 / 6.0);
        float weight = change > uSceneCutThreshold ? 0.0 : uTemporalWeight;
        f0 = mix(f0, p0 * 0.25, weight);
        f1 = mix(f1, p1 * 0.25, weight);
        f2 = mix(f2, p2 * 0.25, weight);
        f3 = mix(f3, p3 * 0.25, weight);
        f4 = mix(f4, p4 * 0.25, weight);
        f5 = mix(f5, p5 * 0.25, weight);
    }

    // Deterministic cell-space dither is anchored to output coordinates, so
    // the pattern never re-randomizes between consecutive video frames.
    float stableNoise = fract(
        (cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029) * 17.0
    );
    float dither = (stableNoise - 0.5) * 0.035;

    q0 = quantizeFeature(f0, dither);
    q1 = quantizeFeature(f1, dither);
    q2 = quantizeFeature(f2, dither);
    q3 = quantizeFeature(f3, dither);
    q4 = quantizeFeature(f4, dither);
    q5 = quantizeFeature(f5, dither);

    float featureCode = packFeatures(q0, q1, q2, q3, q4, q5);
    float lutY = floor(featureCode / 125.0);
    float lutX = featureCode - lutY * 125.0;
    vec2 lutUv = (vec2(lutX, lutY) + vec2(0.5)) / 125.0;
    float encodedGlyph = texture2D(uFeatureLut, lutUv).r;
    float glyphIndex = floor(encodedGlyph * (uCharCount - 1.0) + 0.5);

    // RGBA output: red = selected glyph ID, green/blue = packed feature code.
    gl_FragColor = vec4(
        glyphIndex / 255.0,
        mod(featureCode, 256.0) / 255.0,
        floor(featureCode / 256.0) / 255.0,
        1.0
    );
}
