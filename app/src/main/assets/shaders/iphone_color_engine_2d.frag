#version 300 es
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uTexture;
uniform vec2 uTexelSize;

uniform int uStyleMode;
uniform float uContrast;
uniform float uWarmth;
uniform float uVibrance;
uniform float uExposureLift;
uniform float uClarity;

const vec3 LUMA_WEIGHTS = vec3(0.2126, 0.7152, 0.0722);

float getLuma(vec3 c) {
    return dot(c, LUMA_WEIGHTS);
}

vec3 applyFilmicSCurve(vec3 c, float strength) {
    vec3 clamped = clamp(c, 0.0, 1.0);
    vec3 sCurve = clamped * clamped * (3.0 - 2.0 * clamped);
    float mixAmt = clamp((strength - 1.0) * 1.4, 0.0, 0.85);
    vec3 res = mix(clamped, sCurve, mixAmt);
    res = max(vec3(0.0), res - 0.008 * mixAmt) / (1.0 - 0.008 * mixAmt);
    return clamp(res, 0.0, 1.0);
}

vec3 compressHighlights(vec3 c) {
    float l = getLuma(c);
    if (l <= 0.75) {
        return c;
    }
    float over = l - 0.75;
    float compressed = 0.75 + (over / (1.0 + over * 2.2)) * 0.88;
    float ratio = compressed / max(l, 1e-4);
    return clamp(c * ratio, 0.0, 1.0);
}

float detectSkinMask(vec3 rgb) {
    float maxC = max(rgb.r, max(rgb.g, rgb.b));
    float minC = min(rgb.r, min(rgb.g, rgb.b));
    float sat = (maxC - minC) / max(maxC, 1e-4);
    float rgDiff = rgb.r - rgb.g;
    float gbDiff = rgb.g - rgb.b;
    float condR = smoothstep(0.02, 0.10, rgDiff);
    float condG = smoothstep(-0.01, 0.06, gbDiff);
    float condL = smoothstep(0.14, 0.30, maxC) * (1.0 - smoothstep(0.88, 0.99, maxC));
    float condS = smoothstep(0.08, 0.22, sat) * (1.0 - smoothstep(0.62, 0.82, sat));
    return clamp(condR * condG * condL * condS, 0.0, 1.0);
}

vec3 applySkinSafeVibrance(vec3 c, float vibranceAmt) {
    float l = getLuma(c);
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float sat = maxC - minC;
    float skinMask = detectSkinMask(c);

    float boostFactor = (vibranceAmt - 1.0) * (1.0 - smoothstep(0.25, 0.75, sat));
    float safeBoost = mix(boostFactor, boostFactor * 0.22, skinMask);

    vec3 gray = vec3(l);
    vec3 boosted = mix(gray, c, 1.0 + safeBoost);
    boosted += vec3(0.012, 0.010, 0.009) * skinMask;
    return clamp(boosted, 0.0, 1.0);
}

vec3 applyPseudoLog(vec3 linearRgb) {
    const float a = 5.555556;
    const float b = 0.052272;
    const float c = 0.247190;
    const float d = 0.385537;
    return c * log(a * max(linearRgb, 0.0) + b) / log(10.0) + d;
}

void main() {
    vec3 center = texture(uTexture, vTexCoord).rgb;

    vec3 n = texture(uTexture, vTexCoord + vec2(0.0, uTexelSize.y)).rgb;
    vec3 s = texture(uTexture, vTexCoord - vec2(0.0, uTexelSize.y)).rgb;
    vec3 e = texture(uTexture, vTexCoord + vec2(uTexelSize.x, 0.0)).rgb;
    vec3 w = texture(uTexture, vTexCoord - vec2(uTexelSize.x, 0.0)).rgb;
    vec3 blur = (n + s + e + w) * 0.25;
    vec3 highFreq = clamp(center - blur, vec3(-0.08), vec3(0.08));
    vec3 color = clamp(center + highFreq * uClarity, 0.0, 1.0);

    color.r *= (1.012 + uWarmth * 0.11);
    color.g *= (0.980 + uWarmth * 0.015);
    color.b *= (1.010 - uWarmth * 0.12);
    color = clamp(color, 0.0, 1.0);

    if (uStyleMode == 4) {
        vec3 lin = pow(color, vec3(2.2));
        color = clamp(applyPseudoLog(lin), 0.0, 1.0);
    } else {
        float styleContrast = uContrast;
        float styleLift = uExposureLift;
        float styleVibrance = uVibrance;
        vec3 styleTint = vec3(1.0);

        if (uStyleMode == 1) {
            styleContrast += 0.16;
            styleLift -= 0.03;
            styleVibrance += 0.05;
        } else if (uStyleMode == 2) {
            styleContrast += 0.04;
            styleLift += 0.02;
            styleVibrance += 0.28;
        } else if (uStyleMode == 3) {
            styleContrast += 0.05;
            styleLift += 0.02;
            styleTint = vec3(1.055, 1.010, 0.925);
        }

        float luma = getLuma(color);
        float midShadowWeight = (1.0 - smoothstep(0.15, 0.85, luma));
        color = pow(max(color, vec3(1e-4)), vec3(1.0 / (1.0 + styleLift * 1.45 * midShadowWeight)));
        color = compressHighlights(color);
        color = applyFilmicSCurve(color, styleContrast);
        color = applySkinSafeVibrance(color, styleVibrance);
        color = clamp(color * styleTint, 0.0, 1.0);
    }

    fragColor = vec4(color, 1.0);
}
