#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform samplerExternalOES uTexture;
uniform vec2 uTexelSize;

// Apple Photonic / Smart HDR & Photographic Styles parameters
uniform int uStyleMode;       // 0=Standard, 1=Rich Contrast, 2=Vibrant, 3=Warm Golden, 4=Pseudo-Log
uniform float uContrast;      // Default: 1.18
uniform float uWarmth;        // Range: -1.0 .. +1.0 (default 0.0)
uniform float uVibrance;      // Default: 1.25
uniform float uExposureLift;  // Default: 0.06 (Smart HDR midtone lift)
uniform float uClarity;       // Default: 0.35 (local micro-contrast)
uniform float uFocusPeaking;  // 0.0 = off, 1.0 = on
uniform float uPeakThreshold; // Default: 0.16

const vec3 LUMA_WEIGHTS = vec3(0.2126, 0.7152, 0.0722);

float getLuma(vec3 c) {
    return dot(c, LUMA_WEIGHTS);
}

// Smooth filmic S-curve centered around 0.5 with deep true blacks
vec3 applyFilmicSCurve(vec3 c, float strength) {
    vec3 clamped = clamp(c, 0.0, 1.0);
    vec3 sCurve = clamped * clamped * (3.0 - 2.0 * clamped);
    float mixAmt = clamp((strength - 1.0) * 1.4, 0.0, 0.85);
    vec3 res = mix(clamped, sCurve, mixAmt);
    // Subtle toe anchor for crisp iPhone true blacks
    res = max(vec3(0.0), res - 0.008 * mixAmt) / (1.0 - 0.008 * mixAmt);
    return clamp(res, 0.0, 1.0);
}

// Smooth highlight compression shoulder above 0.75 luma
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

// Skin-tone likelihood detector (R > G > B and warm hue vector)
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

// Skin-safe adaptive vibrance
vec3 applySkinSafeVibrance(vec3 c, float vibranceAmt) {
    float l = getLuma(c);
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float sat = maxC - minC;
    float skinMask = detectSkinMask(c);

    // Muted scene colors receive full boost; already saturated colors & skin tones are protected
    float boostFactor = (vibranceAmt - 1.0) * (1.0 - smoothstep(0.25, 0.75, sat));
    float safeBoost = mix(boostFactor, boostFactor * 0.22, skinMask);

    vec3 gray = vec3(l);
    vec3 boosted = mix(gray, c, 1.0 + safeBoost);

    // Subtle luminous skin polish (+1.5% lift on skin midtones, never orange)
    boosted += vec3(0.012, 0.010, 0.009) * skinMask;
    return clamp(boosted, 0.0, 1.0);
}

// Apple Pseudo-Log flat curve for external LUT grading
vec3 applyPseudoLog(vec3 linearRgb) {
    const float a = 5.555556;
    const float b = 0.052272;
    const float c = 0.247190;
    const float d = 0.385537;
    return c * log(a * max(linearRgb, 0.0) + b) / log(10.0) + d;
}

void main() {
    vec3 center = texture(uTexture, vTexCoord).rgb;

    // 1. Local micro-contrast clarity (5-tap unsharp clarity without OEM ringing halos)
    vec3 n = texture(uTexture, vTexCoord + vec2(0.0, uTexelSize.y)).rgb;
    vec3 s = texture(uTexture, vTexCoord - vec2(0.0, uTexelSize.y)).rgb;
    vec3 e = texture(uTexture, vTexCoord + vec2(uTexelSize.x, 0.0)).rgb;
    vec3 w = texture(uTexture, vTexCoord - vec2(uTexelSize.x, 0.0)).rgb;
    vec3 blur = (n + s + e + w) * 0.25;
    vec3 highFreq = center - blur;
    // Softly clamp halo spikes before adding clarity
    highFreq = clamp(highFreq, vec3(-0.08), vec3(0.08));
    vec3 color = clamp(center + highFreq * uClarity, 0.0, 1.0);

    // 2. Sensor cast neutralization (-0.02 green/magenta tint correction for GN9/JN1 sensors)
    //    plus daylight white balance calibration & user warmth trim
    color.r *= (1.012 + uWarmth * 0.11);
    color.g *= (0.980 + uWarmth * 0.015);
    color.b *= (1.010 - uWarmth * 0.12);
    color = clamp(color, 0.0, 1.0);

    if (uStyleMode == 4) {
        // Pseudo-Log (Flat gamma for external LUT grading)
        vec3 lin = pow(color, vec3(2.2));
        vec3 logCol = applyPseudoLog(lin);
        color = clamp(logCol, 0.0, 1.0);
    } else {
        // Style-specific tuning multipliers
        float styleContrast = uContrast;
        float styleLift = uExposureLift;
        float styleVibrance = uVibrance;
        vec3 styleTint = vec3(1.0);

        if (uStyleMode == 1) { // Rich Contrast
            styleContrast += 0.16;
            styleLift -= 0.03;
            styleVibrance += 0.05;
        } else if (uStyleMode == 2) { // Vibrant
            styleContrast += 0.04;
            styleLift += 0.02;
            styleVibrance += 0.28;
        } else if (uStyleMode == 3) { // Warm Golden
            styleContrast += 0.05;
            styleLift += 0.02;
            styleTint = vec3(1.055, 1.010, 0.925);
        }

        // 3. Smart HDR midtone lift (+0.06 default) weighted for shadow/midtone recovery
        float luma = getLuma(color);
        float midShadowWeight = (1.0 - smoothstep(0.15, 0.85, luma));
        color = pow(max(color, vec3(1e-4)), vec3(1.0 / (1.0 + styleLift * 1.45 * midShadowWeight)));

        // 4. Highlight compression shoulder above 0.75 luma
        color = compressHighlights(color);

        // 5. Filmic S-curve contrast (1.18 default)
        color = applyFilmicSCurve(color, styleContrast);

        // 6. Skin-safe adaptive vibrance (1.25 default)
        color = applySkinSafeVibrance(color, styleVibrance);
        color = clamp(color * styleTint, 0.0, 1.0);
    }

    // 7. Real-time Focus Peaking overlay (Sobel edge magnitude)
    if (uFocusPeaking > 0.5) {
        float lN = getLuma(n);
        float lS = getLuma(s);
        float lE = getLuma(e);
        float lW = getLuma(w);
        float edge = length(vec2(lE - lW, lN - lS));
        if (edge > uPeakThreshold) {
            float peakMix = smoothstep(uPeakThreshold, uPeakThreshold * 2.0, edge);
            color = mix(color, vec3(0.0, 0.96, 1.0), peakMix * 0.9);
        }
    }

    fragColor = vec4(color, 1.0);
}
