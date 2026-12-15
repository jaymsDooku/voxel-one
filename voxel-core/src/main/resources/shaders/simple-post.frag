#version 330 core
in vec2 vUV;
layout(location=0) out vec4 outColor;
layout(location=1) out float outDepth;
uniform sampler2D uScene,uDepth;
void main(){
    float depth=texture(uDepth,vUV).r;
    vec3 color=texture(uScene,vUV).rgb;
    outColor=vec4(max(color,vec3(0)),1);
    outDepth=depth;
}
