#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform samplerExternalOES uRearTex;
uniform samplerExternalOES uFrontTex;
uniform mat4 uRearTexMatrix;
uniform mat4 uFrontTexMatrix;
uniform int uDualLayout; // 0 = PiP rounded inset, 1 = 50/50 Split View
uniform vec2 uResolution;

float roundedBoxSdf(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
    vec2 rearUv = (uRearTexMatrix * vec4(vTexCoord, 0.0, 1.0)).xy;
    vec3 rearColor = texture(uRearTex, rearUv).rgb;

    if (uDualLayout == 1) {
        // 50/50 Vertical Split View (Top = Rear, Bottom = Front)
        if (vTexCoord.y > 0.5) {
            vec2 topUv = vec2(vTexCoord.x, (vTexCoord.y - 0.5) * 1.0 + 0.25);
            vec2 rUv = (uRearTexMatrix * vec4(topUv, 0.0, 1.0)).xy;
            fragColor = vec4(texture(uRearTex, rUv).rgb, 1.0);
        } else {
            vec2 botUv = vec2(vTexCoord.x, vTexCoord.y * 1.0 + 0.25);
            vec2 fUv = (uFrontTexMatrix * vec4(botUv, 0.0, 1.0)).xy;
            fragColor = vec4(texture(uFrontTex, fUv).rgb, 1.0);
        }
        // Crisp 2px divider line
        if (abs(vTexCoord.y - 0.5) < (1.5 / max(uResolution.y, 1.0))) {
            fragColor = vec4(0.08, 0.08, 0.10, 1.0);
        }
        return;
    }

    // Picture-in-Picture (Top-Right rounded floating window)
    vec2 pipCenter = vec2(0.76, 0.77);
    vec2 pipHalfSize = vec2(0.17, 0.14);
    vec2 aspect = vec2(uResolution.x / max(uResolution.y, 1.0), 1.0);
    float dist = roundedBoxSdf((vTexCoord - pipCenter) * aspect, pipHalfSize * aspect, 0.032);

    if (dist < 0.0) {
        vec2 localUv = (vTexCoord - (pipCenter - pipHalfSize)) / (pipHalfSize * 2.0);
        vec2 fUv = (uFrontTexMatrix * vec4(localUv, 0.0, 1.0)).xy;
        vec3 frontColor = texture(uFrontTex, fUv).rgb;
        // Subtle 1.5px titanium border inside PiP
        float border = smoothstep(-0.005, -0.001, dist);
        vec3 pipCol = mix(frontColor, vec3(0.95, 0.75, 0.22), border * 0.75);
        fragColor = vec4(pipCol, 1.0);
    } else {
        fragColor = vec4(rearColor, 1.0);
    }
}
