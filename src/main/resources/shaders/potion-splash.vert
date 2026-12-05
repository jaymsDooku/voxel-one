#version 330 core
uniform mat4 uClip;
uniform vec3 uImpact;
uniform float uSeed, uAge, uHeight;
out float vLight;
out float vAlpha;

float randomValue(float n) { return fract(sin(n * 12.9898) * 43758.5453); }

void main() {
    float seed = uSeed + float(gl_VertexID) * 3.0;
    float angle = float(gl_VertexID) * 2.4 + uSeed;
    float spread = 0.7 + 2.2 * randomValue(seed);
    vec3 velocity = vec3(cos(angle) * spread, 1.1 + 3.0 * randomValue(seed + 1.0), sin(angle) * spread);
    vec3 offset = velocity * uAge;
    offset.y += 0.035 - 5.7 * uAge * uAge;
    gl_Position = uClip * vec4(uImpact + offset, 1.0);
    gl_PointSize = clamp(uHeight * (0.023 + 0.024 * randomValue(seed + 2.0)) / max(0.1, gl_Position.w), 1.0, 18.0);
    vLight = randomValue(seed + 2.0) * 0.32;
    vAlpha = 1.0 - smoothstep(0.28, 0.7, uAge);
}
