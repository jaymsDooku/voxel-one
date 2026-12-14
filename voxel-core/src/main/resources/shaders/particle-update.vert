#version 330 core

// Interleaved feedback matches ParticleLayout and the inputs of particles.vert.
layout(location = 0) in vec4 aPosition; // xyz position, w age
layout(location = 1) in vec4 aVelocity; // xyz velocity, w emitter index
layout(location = 2) in vec4 aOrigin;   // xyz spawn point, w particle seed
uniform float uDt;

out vec4 oPosition;
out vec4 oVelocity;
out vec4 oOrigin;

float hash(float n) {
    return fract(sin(n * 127.1) * 43758.5453);
}

void main() {
    oPosition = aPosition;
    oVelocity = aVelocity;
    oOrigin = aOrigin;
    oPosition.w += uDt;
    if (oPosition.w > 2.5) {
        oPosition = vec4(aOrigin.xyz, 0);
        float seed = aOrigin.w + aPosition.w;
        oVelocity.xyz = vec3(hash(seed) * .7 - .35,
                             .3 + hash(seed + 1.) * .5,
                             hash(seed + 2.) * .7 - .35);
    }
    oVelocity.y += uDt * .08;
    oPosition.xyz += oVelocity.xyz * uDt;
}
