#version 330 core
uniform vec3 uLiquid;
in float vLight;
in float vAlpha;
out vec4 fragColor;

void main() {
    vec2 p = abs(gl_PointCoord * 2.0 - 1.0);
    if (p.x + p.y > 1.45) discard;
    fragColor = vec4(mix(uLiquid, vec3(1.0), vLight), vAlpha);
}
