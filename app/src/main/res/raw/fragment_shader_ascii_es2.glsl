#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uGlyphAtlas;
uniform sampler2D uFeatureLut;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uAtlasColumns;
uniform float uAtlasRows;
uniform float uColorMode;
uniform float uBlackPoint;
uniform float uWhitePoint;
uniform float uMode;
uniform float uRotateGridForDisplay;

varying vec2 vTexSamplingCoord;

vec2 gridToFrameUv(vec2 gridUv) {
    // Media3 can rotate portrait input frames to landscape before encoding.
    // Work in display coordinates so character glyphs remain upright after
    // the MP4 rotation metadata is applied by the player.
    if (uRotateGridForDisplay > 0.5) {
        return vec2(gridUv.y, 1.0 - gridUv.x);
    }
    return gridUv;
}

float sourceLuminance(vec2 gridUv) {
    vec2 frameUv = clamp(gridToFrameUv(gridUv), vec2(0.001), vec2(0.999));
    vec3 rgb = texture2D(uTexSampler, frameUv).rgb;
    return dot(rgb, vec3(0.2126, 0.7152, 0.0722));
}

float normalizedLuminance(vec2 gridUv) {
    float value = sourceLuminance(gridUv);
    return clamp(
        (value - uBlackPoint) / max(0.04, uWhitePoint - uBlackPoint),
        0.0,
        1.0
    );
}

float featureQuantize(float value, float dither) {
    return floor(clamp(value + dither, 0.0, 1.0) * 4.0 + 0.5);
}

void main() {
    vec2 frameUv = vTexSamplingCoord;
    vec2 gridUv = frameUv;
    if (uRotateGridForDisplay > 0.5) {
        gridUv = vec2(1.0 - frameUv.y, frameUv.x);
    }

    vec2 grid = vec2(uCellColumns, uCellRows);
    vec2 cellPosition = floor(gridUv * grid);
    vec2 localPosition = fract(gridUv * grid);
    vec2 cellOrigin = cellPosition / grid;
    vec2 cellSize = 1.0 / grid;
    vec2 cellCenter = cellOrigin + cellSize * 0.5;

    // A 3x2 spatial signature distinguishes glyph shapes, not merely their
    // total darkness. These positions are deliberately inside each cell.
    vec2 p0 = cellOrigin + cellSize * vec2(0.20, 0.30);
    vec2 p1 = cellOrigin + cellSize * vec2(0.50, 0.30);
    vec2 p2 = cellOrigin + cellSize * vec2(0.80, 0.30);
    vec2 p3 = cellOrigin + cellSize * vec2(0.20, 0.70);
    vec2 p4 = cellOrigin + cellSize * vec2(0.50, 0.70);
    vec2 p5 = cellOrigin + cellSize * vec2(0.80, 0.70);

    float f0 = normalizedLuminance(p0);
    float f1 = normalizedLuminance(p1);
    float f2 = normalizedLuminance(p2);
    float f3 = normalizedLuminance(p3);
    float f4 = normalizedLuminance(p4);
    float f5 = normalizedLuminance(p5);

    // Contour mode also compares each sample with context just outside the
    // current character cell. This directional contrast helps preserve edges
    // that would otherwise be averaged away at a cell boundary.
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

    // Increase spatial contrast within the cell. The contour mode combines
    // this with the external context samples above.
    float edgeGain = uMode < 0.5 ? 1.16 : 1.48;
    float adjusted0 = clamp(meanLuma + (f0 - meanLuma) * edgeGain, 0.0, 1.0);
    float adjusted1 = clamp(meanLuma + (f1 - meanLuma) * edgeGain, 0.0, 1.0);
    float adjusted2 = clamp(meanLuma + (f2 - meanLuma) * edgeGain, 0.0, 1.0);
    float adjusted3 = clamp(meanLuma + (f3 - meanLuma) * edgeGain, 0.0, 1.0);
    float adjusted4 = clamp(meanLuma + (f4 - meanLuma) * edgeGain, 0.0, 1.0);
    float adjusted5 = clamp(meanLuma + (f5 - meanLuma) * edgeGain, 0.0, 1.0);

    // Deterministic cell-anchored dither breaks up 5-level quantization bands.
    // It is fixed in output space, so it does not introduce random frame noise.
    float stableNoise = fract(
        (cellPosition.x * 0.75487766 + cellPosition.y * 0.56984029) * 17.0
    );
    float dither = (stableNoise - 0.5) * 0.045;

    float glyphIndex;
    if (uMode > 1.5) {
        // Density-only fallback, using the same measured and sorted font atlas.
        glyphIndex = floor(meanLuma * (uCharCount - 1.0) + 0.5);
    } else {
        // Pack six 0..4 feature levels into a base-5 address.
        float q0 = featureQuantize(adjusted0, dither);
        float q1 = featureQuantize(adjusted1, dither);
        float q2 = featureQuantize(adjusted2, dither);
        float q3 = featureQuantize(adjusted3, dither);
        float q4 = featureQuantize(adjusted4, dither);
        float q5 = featureQuantize(adjusted5, dither);
        float lutIndex = (((((q0 * 5.0 + q1) * 5.0 + q2) * 5.0 + q3) * 5.0 + q4) * 5.0 + q5);
        float lutY = floor(lutIndex / 125.0);
        float lutX = lutIndex - lutY * 125.0;
        vec2 lutUv = (vec2(lutX, lutY) + vec2(0.5)) / 125.0;
        float encodedGlyph = texture2D(uFeatureLut, lutUv).r;
        glyphIndex = floor(encodedGlyph * 255.0 + 0.5);
    }

    // The atlas is tiled, keeping its dimensions below common GLES2 texture limits.
    float tileX = mod(glyphIndex, uAtlasColumns);
    float tileY = floor(glyphIndex / uAtlasColumns);
    float atlasU = (tileX + 0.035 + clamp(localPosition.x, 0.0, 1.0) * 0.93) / uAtlasColumns;
    float atlasV = (tileY + 0.04 + (1.0 - clamp(localPosition.y, 0.0, 1.0)) * 0.92) / uAtlasRows;
    float glyphMask = texture2D(uGlyphAtlas, vec2(atlasU, atlasV)).a;

    vec2 frameCenter = gridToFrameUv(cellCenter);
    vec3 sourceColor = texture2D(
        uTexSampler,
        clamp(frameCenter, vec2(0.001), vec2(0.999))
    ).rgb;
    vec3 inkColor = mix(vec3(1.0), sourceColor, uColorMode);
    gl_FragColor = vec4(inkColor * glyphMask, 1.0);
}
