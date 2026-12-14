#version 330 core

in vec3 vColor;
in float vAlpha;
out vec4 fragColor;

void main() {
    vec2 offset = gl_PointCoord * 2. - 1.;
    float radiusSquared = dot(offset, offset);
    if (radiusSquared > 1.) discard;
    fragColor = vec4(vColor * exp(-radiusSquared * 4.) * vAlpha * .35, 0);
}
