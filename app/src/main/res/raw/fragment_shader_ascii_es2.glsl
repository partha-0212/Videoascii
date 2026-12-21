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
    vec2 sampleRadius = vec2(0.34) / grid;

    // Nine-point cell average. This is more stable than a single pixel and
    // preserves the broad shapes that matter at small source resolutions.
    float luminance = luminanceAt(cellCenter);
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x, 0.0));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x, 0.0));
    luminance += luminanceAt(cellCenter + vec2(0.0, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2(0.0,  sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x,  sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x,  sampleRadius.y));
    luminance *= (1.0 / 9.0);

    // One clip-wide black/white range keeps exposure stable over the animation.
    float normalizedLuma = clamp(
        (luminance - uBlackPoint) / max(0.04, uWhitePoint - uBlackPoint),
        0.0,
        1.0
    );
    normalizedLuma = pow(normalizedLuma, uGamma);

    // The atlas runs sparse -> dense and the app draws WHITE glyphs on BLACK.
    // Therefore bright source pixels must select denser (higher-index) glyphs.
    // The previous (1.0 - normalizedLuma) inverted the portrait.
    float glyphIndex = floor(
        normalizedLuma * (uCharCount - 1.0) + 0.5
    );

    // Keep sampling within the selected tile to prevent adjacent-glyph bleed.
    float atlasU = (
        glyphIndex + 0.025 + clamp(localPosition.x, 0.0, 1.0) * 0.95
    ) / uCharCount;
    float atlasV = 0.04 + (1.0 - clamp(localPosition.y, 0.0, 1.0)) * 0.92;
    float glyphMask = texture2D(uGlyphAtlas, vec2(atlasU, atlasV)).a;

    vec3 sourceColor = texture2D(uTexSampler, cellCenter).rgb;
    vec3 inkColor = mix(vec3(1.0), sourceColor, uColorMode);
    gl_FragColor = vec4(inkColor * glyphMask, 1.0);
}
