// R32UI: 16^3 block directory, 256 material entries, four fine codes per word.
uniform usamplerBuffer uBrick;
uniform mat4 uViewFromClip,uLocalFromView,uClipFromLocal;
uniform vec3 uBrickOrigin;
uniform int uBrickDiagnostic;
in vec2 vUV;
vec3 vColor,vNormal,vWorldPosition,vSurface;

int address(ivec3 cell){return cell.x+16*cell.y+256*cell.z;}
uint word(int index){return texelFetch(uBrick,index).r;}

// Choose the fine cell just *after* the crossing. A block-size jump can
// coincide with an interior fine plane on another axis. Check those planes
// too, both for negative travel and for the X/Y/Z normal priority.
ivec3 enteredCell(vec3 origin,vec3 ray,float t,inout int axis){
    vec3 p=origin+t*ray;
    ivec3 cell=ivec3(floor(p));
    for(int k=2;k>=0;k--)if(ray[k]!=0.){
        float edge=round(p[k]);
        float crossing=(edge-origin[k])/ray[k];
        if(abs(crossing-t)<=.00003){
            cell[k]=int(edge)-(ray[k]<0.?1:0);
            axis=k;
        }
    }
    return cell;
}

bool brickHit(out uint material){
    vec2 xy=vUV*2.-1.;
    // Unproject in view space. Folding the camera translation into this inverse
    // subtracts large, nearly equal values at the far plane, changing grazing hits.
    vec4 nearH=uViewFromClip*vec4(xy,-1,1),farH=uViewFromClip*vec4(xy,1,1);
    vec3 origin=16.*(uLocalFromView*vec4(nearH.xyz/nearH.w,1)).xyz;
    vec3 ray=normalize(mat3(uLocalFromView)*(farH.xyz*nearH.w-nearH.xyz*farH.w));
    // Half-open slabs. Resolve simultaneous crossings in X,Y,Z order for normals.
    float enter=-1e30,leave=1e30;
    int axis=0;
    for(int k=0;k<3;k++){
        if(abs(ray[k])<1e-8){
            if(origin[k]<0.||origin[k]>=256.)return false;
            ray[k]=0.;
        }else{
            float a=-origin[k]/ray[k],b=(256.-origin[k])/ray[k];
            if(min(a,b)>enter){enter=min(a,b);axis=k;}
            leave=min(leave,max(a,b));
        }
    }
    float t=max(0.,enter);
    if(t>=leave)return false;
    ivec3 cell=enteredCell(origin,ray,t,axis);
    uint previous=0u;
    // At most 3*256 planes cross a ray. One extra iteration handles a solid exit.
    for(int iteration=0;iteration<770;iteration++){
        bool outside=any(lessThan(cell,ivec3(0)))||any(greaterThanEqual(cell,ivec3(256)));
        uint entry=outside?0u:word(address(cell/16));
        uint type=entry;
        if(entry>255u){
            int index=address(cell&ivec3(15));
            type=(word(int(entry)+index/4)>>uint((index&3)*8))&255u;
        }
        // A clipped ray starting in solid sees the first exit, never the near plane.
        if(iteration==0&&enter<0.)previous=type;
        if((previous==0u)!=(type==0u)){
            material=type!=0u?type:previous;
            vNormal=vec3(0);vNormal[axis]=(type!=0u?-1.:1.)*sign(ray[axis]);
            vec3 local=(origin+t*ray)/16.;
            vec4 clip=uClipFromLocal*vec4(local,1);
            if(clip.w<=0.||clip.z>clip.w)return false;
            gl_FragDepth=max(0.,.5+.5*clip.z/clip.w);
            vWorldPosition=local+uBrickOrigin;
            uint surface=word(4096+int(material==1u&&vNormal.y<1.?2u:material));
            vColor=vec3((surface>>16)&255u,(surface>>8)&255u,surface&255u)/255.;
            vSurface=vec3(0.,.85,float(surface>>24)-1.);
            return true;
        }
        if(outside)return false;
        previous=type;
        // Uniform blocks skip all interior fine planes, including in empty space.
        int side=entry>255u?1:16;
        ivec3 edge=(cell/side)*side;
        vec3 next=vec3(1e30);
        for(int k=0;k<3;k++)if(ray[k]!=0.){
            if(ray[k]>0.)edge[k]+=side;
            next[k]=(float(edge[k])-origin[k])/ray[k];
        }
        t=min(next.x,min(next.y,next.z));
        if(side==16){
            cell=enteredCell(origin,ray,t,axis);
            continue;
        }
        for(int k=2;k>=0;k--)if(next[k]<=t+.00003){
            cell[k]=edge[k]-(ray[k]<0.?1:0);
            axis=k;
        }
    }
    return false;
}
