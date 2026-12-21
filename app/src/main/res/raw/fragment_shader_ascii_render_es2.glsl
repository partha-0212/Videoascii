#version 100
precision highp float;

uniform sampler2D uTexSampler;
uniform sampler2D uGlyphAtlas;
uniform sampler2D uGlyphIndexTexture;
uniform float uCellColumns;
uniform float uCellRows;
uniform float uCharCount;
uniform float uAtlasColumns;
uniform float uAtlasRows;
uniform float uColorMode;
uniform float uRotateGridForDisplay;

varying vec2 vTexSamplingCoord;

vec2 gridToFrameUv(vec2 gridUv) {
    if (uRotateGridForDisplay > 0.5) {
        return vec2(gridUv.y, 1.0 - gridUv.x);
    }
    return gridUv;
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
    vec2 cellCenter = (cellPosition + vec2(0.5)) / grid;

    float encodedGlyph = texture2D(uGlyphIndexTexture, cellCenter).r;
    float glyphIndex = floor(encodedGlyph * 255.0 + 0.5);
    float tileX = mod(glyphIndex, uAtlasColumns);
    float tileY = floor(glyphIndex / uAtlasColumns);

    float atlasU = (
        tileX + 0.035 + clamp(localPosition.x, 0.0, 1.0) * 0.93
    ) / uAtlasColumns;
    float atlasV = (
        tileY + 0.04 + (1.0 - clamp(localPosition.y, 0.0, 1.0)) * 0.92
    ) / uAtlasRows;
    float glyphMask = texture2D(uGlyphAtlas, vec2(atlasU, atlasV)).a;

    vec3 sourceColor = texture2D(
        uTexSampler,
        clamp(frameUv, vec2(0.001), vec2(0.999))
    ).rgb;
    vec3 inkColor = mix(vec3(1.0), sourceColor, uColorMode);
    gl_FragColor = vec4(inkColor * glyphMask, 1.0);
}
