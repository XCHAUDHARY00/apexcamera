#version 300 es
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uTexUnder; // -1.5 EV frame (protects bright skies & highlights)
uniform sampler2D uTexBase;  //  0.0 EV base OIS frame
uniform sampler2D uTexOver;  // +1.2 EV frame (lifts dark shadows cleanly)
uniform vec2 uTexelSize;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float computeWeight(sampler2D tex, vec2 uv) {
    vec3 c = texture(tex, uv).rgb;
    float l = dot(c, LUMA);

    // 1. Contrast weight via 4-neighbor Laplacian
    float lN = dot(texture(tex, uv + vec2(0.0, uTexelSize.y)).rgb, LUMA);
    float lS = dot(texture(tex, uv - vec2(0.0, uTexelSize.y)).rgb, LUMA);
    float lE = dot(texture(tex, uv + vec2(uTexelSize.x, 0.0)).rgb, LUMA);
    float lW = dot(texture(tex, uv - vec2(uTexelSize.x, 0.0)).rgb, LUMA);
    float contrast = abs(4.0 * l - (lN + lS + lE + lW)) + 0.02;

    // 2. Saturation weight (std dev across R, G, B)
    float mean = (c.r + c.g + c.b) / 3.0;
    float sat = sqrt(((c.r - mean) * (c.r - mean) +
                      (c.g - mean) * (c.g - mean) +
                      (c.b - mean) * (c.b - mean)) / 3.0) + 0.05;

    // 3. Well-exposedness Gaussian weight centered at 0.5 (sigma = 0.22)
    vec3 diff = c - vec3(0.5);
    vec3 expGauss = exp(-0.5 * (diff * diff) / (0.22 * 0.22));
    float exposedness = expGauss.r * expGauss.g * expGauss.b + 0.001;

    return pow(contrast, 1.0) * pow(sat, 1.0) * pow(exposedness, 1.2);
}

void main() {
    vec3 cUnder = texture(uTexUnder, vTexCoord).rgb;
    vec3 cBase  = texture(uTexBase,  vTexCoord).rgb;
    vec3 cOver  = texture(uTexOver,  vTexCoord).rgb;

    float wUnder = computeWeight(uTexUnder, vTexCoord);
    float wBase  = computeWeight(uTexBase,  vTexCoord);
    float wOver  = computeWeight(uTexOver,  vTexCoord);

    // Anti-ghosting consistency check against 0 EV OIS base frame
    // Compensate expected EV scaling before checking motion difference
    float lBase = dot(cBase, LUMA);
    float lUnderComp = clamp(dot(cUnder, LUMA) * 2.1, 0.0, 1.0);
    float lOverComp  = clamp(dot(cOver,  LUMA) * 0.52, 0.0, 1.0);

    float ghostUnder = 1.0 - smoothstep(0.18, 0.42, abs(lUnderComp - lBase));
    float ghostOver  = 1.0 - smoothstep(0.18, 0.42, abs(lOverComp - lBase));

    wUnder *= ghostUnder;
    wOver  *= ghostOver;
    wBase   = max(wBase, 0.08); // Always anchor to OIS base frame

    float sumW = wUnder + wBase + wOver + 1e-5;
    vec3 fused = (cUnder * wUnder + cBase * wBase + cOver * wOver) / sumW;

    fragColor = vec4(clamp(fused, 0.0, 1.0), 1.0);
}
