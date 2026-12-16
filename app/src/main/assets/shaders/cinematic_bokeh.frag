#version 300 es
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uColorTex;
uniform sampler2D uDepthMaskTex;
uniform vec2 uTexelSize;

uniform float uAperture;      // f/1.4 .. f/16.0
uniform vec2 uFocusPoint;     // Normalized [0..1, 0..1] tap-to-track point
uniform float uFocusPlane;    // Smoothly lerped focus depth (0.6s rack focus)
uniform float uHasMask;       // 1.0 if MediaPipe depth mask valid, 0.0 fallback

const float GOLDEN_ANGLE = 2.39996323;
const int BOKEH_TAPS = 16;

float computeBlurWeight(float depthVal, float focusPlane) {
    // Distance from focal plane determines Circle of Confusion
    float coc = abs(depthVal - focusPlane);
    return smoothstep(0.08, 0.72, coc);
}

void main() {
    vec4 centerSample = texture(uColorTex, vTexCoord);

    // Map f/1.4..f/16 to physical pixel CoC radius
    // f/1.4 -> ~22 texels, f/2.8 -> ~12 texels, f/16 -> ~0 texels
    float apertureScale = clamp((16.0 - uAperture) / (16.0 - 1.4), 0.0, 1.0);
    float maxRadius = pow(apertureScale, 1.35) * 24.0;

    if (maxRadius < 0.5) {
        fragColor = centerSample;
        return;
    }

    // Subject confidence mask: 1.0 = foreground subject, 0.0 = background
    float maskConfidence = uHasMask > 0.5
        ? texture(uDepthMaskTex, vTexCoord).r
        : (1.0 - smoothstep(0.18, 0.55, length((vTexCoord - uFocusPoint) * vec2(1.0, 1.35))));

    // Support racking focus between foreground subject (plane ~1.0) and background (plane ~0.0)
    float centerBlurAmt = computeBlurWeight(maskConfidence, uFocusPlane);

    if (centerBlurAmt < 0.02) {
        fragColor = centerSample;
        return;
    }

    vec3 accumColor = centerSample.rgb;
    float accumWeight = 1.0;

    for (int i = 0; i < BOKEH_TAPS; i++) {
        float fi = float(i) + 0.5;
        float r = sqrt(fi / float(BOKEH_TAPS)) * maxRadius * centerBlurAmt;
        float theta = fi * GOLDEN_ANGLE;
        vec2 offset = vec2(cos(theta), sin(theta)) * r * uTexelSize;
        vec2 sampleUv = clamp(vTexCoord + offset, vec2(0.001), vec2(0.999));

        vec3 tapColor = texture(uColorTex, sampleUv).rgb;
        float tapMask = uHasMask > 0.5
            ? texture(uDepthMaskTex, sampleUv).r
            : (1.0 - smoothstep(0.18, 0.55, length((sampleUv - uFocusPoint) * vec2(1.0, 1.35))));

        // Edge-aware foreground bleed protection: prevent sharp foreground from leaking into background bokeh
        float tapBlurAmt = computeBlurWeight(tapMask, uFocusPlane);
        float bleedGuard = mix(0.15, 1.0, smoothstep(0.05, 0.45, tapBlurAmt));

        // Optical specular highlight bloom weighting (cat's-eye / circular bokeh discs)
        float tapLuma = dot(tapColor, vec3(0.2126, 0.7152, 0.0722));
        float specularBoost = 1.0 + smoothstep(0.68, 0.98, tapLuma) * 2.4;

        float w = bleedGuard * specularBoost;
        accumColor += tapColor * w;
        accumWeight += w;
    }

    vec3 bokehResult = accumColor / max(accumWeight, 1e-4);
    fragColor = vec4(mix(centerSample.rgb, bokehResult, centerBlurAmt), 1.0);
}
