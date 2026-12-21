#version 100
precision highp float;
uniform sampler2D uTexSampler;
uniform sampler2D uGlyphAtlas;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uColorMode;
varying vec2 vTexSamplingCoord;

float luminanceAt(vec2 uv) {
    vec3 rgb = texture2D(uTexSampler, clamp(uv, vec2(0.001), vec2(0.999))).rgb;
    return dot(rgb, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec2 grid = vec2(uCellColumns, uCellRows);
    vec2 cellPosition = floor(vTexSamplingCoord * grid);
    vec2 localPosition = fract(vTexSamplingCoord * grid);
    vec2 cellCenter = (cellPosition + vec2(0.5)) / grid;
    vec2 sampleRadius = vec2(0.34) / grid;

    float luminance = luminanceAt(cellCenter);
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x, -sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2(-sampleRadius.x,  sampleRadius.y));
    luminance += luminanceAt(cellCenter + vec2( sampleRadius.x,  sampleRadius.y));
    luminance *= 0.2;

    float glyphIndex = floor((1.0 - clamp(luminance, 0.0, 1.0)) * (uCharCount - 1.0) + 0.5);
    float atlasU = (glyphIndex + clamp(localPosition.x, 0.015, 0.985)) / uCharCount;
    float atlasV = 1.0 - clamp(localPosition.y, 0.015, 0.985);
    float glyphMask = texture2D(uGlyphAtlas, vec2(atlasU, atlasV)).a;

    vec3 sourceColor = texture2D(uTexSampler, cellCenter).rgb;
    vec3 inkColor = mix(vec3(1.0), sourceColor, uColorMode);
    gl_FragColor = vec4(inkColor * glyphMask, 1.0);
}
