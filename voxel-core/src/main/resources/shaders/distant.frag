#version 330 core
#include "shaders/atmosphere-common.glsl"
in vec3 vColor,vNormal,vWorldPosition;
flat in vec3 vSurface;
uniform sampler2DArray uMaterials;
uniform float uSlopeReduction,uTextureReduction;
uniform float uMaterialMean[12];
out vec4 fragColor;
uniform float uDaylight,uAmbient,uLodFade;
uniform int uLodParent;
uniform vec3 uDebugTint;
uniform vec3 uLightDirection,uCameraPosition,uDetailOrigin,uTerrainMinimum,uTerrainMaximum;
uniform int uDetailRows[16],uFog;
uniform samplerCube uEnvironment;
uniform sampler2DShadow uDistantShadow;
uniform mat4 uDistantShadowMatrix;
uniform int uDistantShadowEnabled;

float sunVisibility(vec3 normal){
    if(uDistantShadowEnabled==0)return 1.;
    vec3 p=(uDistantShadowMatrix*vec4(vWorldPosition,1.)).xyz*.5+.5;
    float edge=max(abs(p.x-.5),abs(p.y-.5));
    if(edge>=.5||p.z<=0.||p.z>=1.)return 1.;
    float texel=1./float(textureSize(uDistantShadow,0).x);
    float cosine=clamp(dot(normal,-uLightDirection),0.,1.);
    float slope=sqrt(max(0.,1.-cosine*cosine))/max(.2,cosine);
    p.z-=texel*(.45+.7*slope);
    float lit=0.;
    for(int i=0;i<4;i++){
        vec2 offset=vec2(float(i&1),float(i>>1))-.5;
        lit+=textureLod(uDistantShadow,p+vec3(offset*texel,0.),0.);
    }
    return mix(.25*lit,1.,smoothstep(.46,.5,edge));
}

// Crossfade neighbouring world scales before their 32x32 texels become
// subpixel. Explicit gradients keep filtering valid after the coverage discards.
float groundShade(vec2 uv, vec2 dx, vec2 dy, float layer, float mean, float footprint){
    if(footprint>=10.) return mean;
    float shade=mean;
    if(footprint<.25){
        float medium=textureGrad(uMaterials,vec3(uv/8.,layer),dx/8.,dy/8.).r;
        shade=mix(mean,medium,.65);
        if(footprint<.08){
            float fine=textureGrad(uMaterials,vec3(uv,layer),dx,dy).r;
            return mix(fine,shade,smoothstep(.02,.08,footprint));
        }
    }
    if(footprint>.10 && footprint<2.){
        float broad=textureGrad(uMaterials,vec3(uv/64.,layer),dx/64.,dy/64.).r;
        shade=mix(shade,mix(mean,broad,.60),smoothstep(.10,.25,footprint));
    }
    if(footprint>1.){
        float farBand=textureGrad(uMaterials,vec3(uv/256.,layer),dx/256.,dy/256.).r;
        shade=mix(shade,mix(mean,farBand,.55),smoothstep(1.,2.,footprint));
    }
    return mix(shade,mean,smoothstep(3.,10.,footprint));
}

// Directions match the mesher's quantized central differences. The geometric
// normal still controls UV projection, face masks, debug and shadow bias.
vec3 terrainLighting(vec3 normal,int hint){
    if(hint<=0) return normal;
    const vec2 directions[8]=vec2[8](vec2(1,0),vec2(.707,.707),vec2(0,1),vec2(-.707,.707),
                                     vec2(-1,0),vec2(-.707,-.707),vec2(0,-1),vec2(.707,-.707));
    vec2 d=directions[(hint-1)&7]*(hint<=8?.35:hint<=16?.85:1.7);
    vec3 slope=normalize(vec3(d.x,1.,d.y));
    return normalize(mix(normal,slope,.8*(1.-uSlopeReduction)));
}

void main(){
    // Axis-aligned faces use the same world planes as the near triplanar shader.
    // Compute derivatives for the full quad, before transition and detail discards.
    vec3 axis=abs(vNormal);
    vec2 uv=axis.x>.5?vWorldPosition.zy:(axis.y>.5?vWorldPosition.xz:vWorldPosition.xy);
    vec2 dx=dFdx(uv),dy=dFdy(uv);
    float dither=fract(sin(dot(floor(gl_FragCoord.xy),vec2(12.9898,78.233)))*43758.5453);
    if(uLodParent==1?dither<uLodFade:dither>=uLodFade)discard;
    if(any(lessThan(vWorldPosition.xz,uTerrainMinimum.xz))||any(greaterThan(vWorldPosition.xz,uTerrainMaximum.xz)))discard;
    ivec2 c=ivec2(floor((vWorldPosition.xz-vNormal.xz*.125)/16.))-ivec2(uDetailOrigin.xz);
    if(c.x>=0&&c.x<16&&c.y>=0&&c.y<16&&(uDetailRows[c.y]&(1<<c.x))!=0)discard;
    vec3 N=normalize(vNormal),V=normalize(uCameraPosition-vWorldPosition);
    if(any(greaterThan(uDebugTint, vec3(0)))) {
        fragColor=vec4(uDebugTint*(.55+.45*max(N.y,0.)),1);
        return;
    }
    vec3 albedo=vColor;
    // Attribute 4 is either emission/roughness/layer or a negative signed
    // byte on coarse quads. -1 means plain colour in the latter layout.
    bool coarse=vSurface.x<0.;
    int code=int(-vSurface.x)-2;
    float layer=coarse ? (code<0 ? -1. : float(code%5)) : vSurface.z;
    int hint=coarse ? code/5 : int(max(0.,-vSurface.y));
    if(layer>=0. && (!coarse || layer<=4.)){
        float footprint=max(length(dx),length(dy));
        float mean=uMaterialMean[int(layer)];
        float shade;
        if(layer<=4.){
            shade=mix(groundShade(uv,dx,dy,layer,mean,footprint),mean,uTextureReduction);
        }else{
            float detail=textureGrad(uMaterials,vec3(uv,layer),dx,dy).r;
            float broad=textureGrad(uMaterials,vec3(uv/8.,layer),dx/8.,dy/8.).r;
            shade=mix(detail,mix(mean,broad,.65),smoothstep(.04,.4,footprint));
            shade=mix(shade,mean,smoothstep(.5,2.,footprint));
        }
        // The coarse colour already contains the material mean.
        albedo*=coarse ? shade/mean : shade;
    }
    vec3 solar=uPlanetLighting==1?atmosphereDirect(vWorldPosition-uAtmosphereWorldCamera)/ATM_PI:vec3(1.5,1.38,1.15)*uDaylight;
    solar*=sunVisibility(N);
    vec3 lighting=terrainLighting(N,hint);
    vec3 sky=uPlanetLighting==1?textureLod(uEnvironment,lighting,7.).rgb:vec3(.24,.32,.45)*uAmbient;
    vec3 color=pow(max(albedo,vec3(0)),vec3(2.2))*(sky+solar*max(dot(lighting,normalize(-uLightDirection)),0.));
    color+=textureLod(uEnvironment,reflect(-V,N),6.).rgb*.018;
    if(uFog==1){
        vec3 t,l;atmosphereAerial(vWorldPosition,8,t,l);color=color*t+l;
    }

    fragColor=vec4(color,1);
}
