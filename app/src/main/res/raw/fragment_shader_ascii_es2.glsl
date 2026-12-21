#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uGlyphAtlas;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uColorMode;
uniform float uBlackPoint;
uniform float uWhitePoint;
uniform float uGamma;

varying vec2 vTexSamplingCoord;

float luminanceAt(vec2 uv) {
    vec3 rgb = texture2D(
        uTexSampler,
        clamp(uv, vec2(0.001), vec2(0.999))
    ).rgb;
    return dot(rgb, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec2 grid = vec2(uCellColumns, uCellRows);
    vec2 cellPosition = floor(vTexSamplingCoord * grid);
    vec2 localPosition = fract(vTexSamplingCoord * grid);
    vec2 cellCenter = (cellPosition + vec2(0.5)) / grid;
    vec2 sampleRadius = vec2(0.30) / grid;

    // Average the centre and four interior samples of the source cell.
    // This suppresses camera noise and prevents a single bright/dark pixel
    // from selecting an entirely different glyph.
    float luminance = luminanceAt(cellCenter);
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x,  sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x,  sampleRadius.y));
    luminance *= 0.2;

    // Apply one clip-wide black/white point range. The same levels are used
    // for every frame, so contrast is improved without frame-to-frame pumping.
    float normalizedLuma = clamp(
        (luminance - uBlackPoint) / max(0.04, uWhitePoint - uBlackPoint),
        0.0,
        1.0
    );
    normalizedLuma = pow(normalizedLuma, uGamma);

    // The atlas is pre-sorted by measured ink coverage (sparse -> dense).
    float glyphIndex = floor(
        (1.0 - normalizedLuma) * (uCharCount - 1.0) + 0.5
    );

    // Stay inside each atlas tile to avoid linear-filter bleed from adjacent glyphs.
    float atlasU = (
        glyphIndex + 0.045 + clamp(localPosition.x, 0.0, 1.0) * 0.91
    ) / uCharCount;
    float atlasV = 0.04 + (1.0 - clamp(localPosition.y, 0.0, 1.0)) * 0.92;
    float glyphMask = texture2D(uGlyphAtlas, vec2(atlasU, atlasV)).a;

    vec3 sourceColor = texture2D(uTexSampler, cellCenter).rgb;
    vec3 inkColor = mix(vec3(1.0), sourceColor, uColorMode);
    gl_FragColor = vec4(inkColor * glyphMask, 1.0);
}
