precision highp float;
precision highp int;
layout(location=0) in vec4 pos;
layout(location=1) in vec4 tex;
layout(location=2) in vec4 at;
layout(location=3) in vec4 item;
layout(location=4) in vec4 motion;
#ifdef VULKAN
layout(push_constant) uniform Frame {
 vec4 param; ivec4 scoreDigits; ivec4 seatFlags; ivec4 roundGlyphs; vec4 landing;
 vec4 lens;
};
layout(location=0) out vec2 uv;
layout(location=1) out mediump float brightness;
layout(location=2) out mediump vec4 marker;
#else
uniform vec4 param;
uniform ivec4 scoreDigits,seatFlags,roundGlyphs;
uniform vec4 landing,lens;
out vec2 uv;
out mediump float brightness;
out mediump vec4 marker;
#endif
// The body, score windows, indicators and ceramic sticks share the tiles'
// camera, clip space and depth test, even as a new stick seats in the slot.
vec4 projectTable(vec3 p){
 float d=lens.z+lens.x*p.y-lens.y*p.z;
 return vec4(p.x*param.x,(lens.y*p.y+lens.x*p.z)*param.y+param.z*d,2.*(d-lens.z),d);
}
void instrument(){
 int kind=int(pos.w),k=int(tex.w),flags=seatFlags[k];
 bool dealer=(flags&3)==0,lit=(flags&4)!=0;
 vec3 p=pos.xyz;
 uv=vec2(0.);
 if(kind==25){
  p.xy=landing.xy+p.xy*landing.zw;
  marker=vec4(tex.xyz,-2.);
 }else if(kind<20){
  // Hidden sticks must not write to the depth buffer.
  if(kind==12){
   if((flags&8)==0){gl_Position=vec4(2.,2.,2.,1.);return;}
   float rest=float((flags>>8)&255)/255.;
   vec2 side=k==0?vec2(1.,0.):k==1?vec2(0.,1.):k==2?vec2(-1.,0.):vec2(0.,-1.);
   vec2 outward=vec2(side.y,-side.x);
   p.xy+=(.66*outward-.29*side)*rest*rest;
   p.z+=.39*rest*(2.-rest);
  }
  vec3 tint=tex.xyz;
  if(kind==11&&!lit)tint=vec3(.095,.143,.144);
  if(kind==13&&!dealer)tint=vec3(.144,.247,.249)*(.73+.35*tint.r);
  marker=vec4(tint,-2.);
 }else{
  int slot=int(tex.z),glyph=0;
  vec3 paper=vec3(1.,.971,.874);
  brightness=0.;
  if(kind==20){
   int count=(flags>>4)&7;
   if(slot>=count){gl_Position=vec4(2.,2.,2.,1.);return;}
   glyph=(scoreDigits[k]>>(slot*4))&15;
   vec2 axis=(k==1)?vec2(0.,1.):(k==3)?vec2(0.,-1.):vec2(1.,0.);
   p.xy+=axis*(.23*float(6-count));
   if(lit)paper=vec3(1.,.795,.369);
   if((flags&128)!=0)paper=vec3(1.,.55,.446);
  }else if(kind==21){
   glyph=11+(flags&3);
   brightness=dealer?2.:1.;
  }else{
   if(kind==22)glyph=slot==2?19:roundGlyphs[slot];
   else if(kind==23){glyph=roundGlyphs[2+slot];paper=vec3(.668,1.,.889);}
   else{glyph=20;paper=vec3(.765,.855,.805);}
   brightness=3.;
  }
  vec2 cell=vec2(float(glyph%16),float(glyph/16));
  uv=(vec2(.5,1600.5)+128.*cell+127.*tex.xy)/vec2(2048.,3072.);
  marker=vec4(paper,-3.);
 }
 if(kind!=25)p*=param.w;
 gl_Position=projectTable(p);
}
void main(){
 brightness=tex.z;
 marker=vec4(0.,0.,0.,1.);
 if(pos.w>9.5){
  instrument();
 }else if(pos.w < -1.5){
  gl_Position=vec4(pos.xy,.7,1.);
  marker=vec4(param.xyz,-1.);
  brightness=param.w; // The meter and its contact shadow leave together.
  uv=(vec2(.5)+tex.xy*vec2(2047.,1023.))/vec2(2048.,3072.);
 }else{
  float id=item.y;
  vec3 p=pos.xyz;
  vec2 faceUV=tex.xy;
  float c=cos(motion.w),s=sin(motion.w);
  vec2 halfExtent=abs(motion.x)*vec2(.5,.31)+abs(motion.y)*vec2(.31,.5);
  mat2 r=mat2(at.z,at.w,-at.w,at.z);
  if(pos.w<-.5){
   // Two footprints in the same quad. A sharp core hugs the bottom edge
   // while a diffuse shadow falls forward away from the overhead light.
   // Compute the two signed-distance coordinate systems per vertex.
   float height=clamp(item.z/item.x,0.,2.);
   float wall=smoothstep(.72,.987,abs(s));
   vec2 foot=vec2(halfExtent.x,mix(.66*abs(c)+halfExtent.y*abs(s),halfExtent.y,wall));
   vec2 base=vec2(0.,.66*c*sign(s)*wall);
   vec2 drift=transpose(r)*vec2(.074,-.142)*(1.+.43*wall+1.5*height);
   vec2 halo=foot+vec2(.039,.052)+vec2(.017,.092)*wall+.082*height;
   vec2 q=p.xy*(1.45*halo+.5*abs(drift))+.5*drift;
   p.xy=r*(base+q);
   uv=.5+vec2(.362,.384)*q/foot;
   marker=vec4(.5+vec2(.362,.384)*(q-drift)/halo,-1.,1./(1.+height*.95));
   brightness=wall;
  }else{
   // Roll about the centre of the solid, including the lower cap and bevels.
   mat2 roll=mat2(motion.x,-motion.y,motion.y,motion.x);
   mat2 pitch=mat2(c,-s,s,c);
   p.xz=roll*(p.xz-vec2(0.,.31));
   // Pitch the solid up on its short edge. Its gold back points inward.
   p.yz=pitch*p.yz;
   p.z+=.66*abs(s)+halfExtent.y*abs(c);
   p.xy=r*p.xy;
   if(pos.w>1.5){
    id=35.;
    if(s<0.)faceUV.y=1.-faceUV.y;
   }
   else if(pos.w>.5){
    id=180.;
    faceUV=vec2(.5,tex.y*(1.-.41*abs(s)));
    vec3 n=tex.xzw;
    n.xz=roll*n.xz;
    n.yz=pitch*n.yz;
    n.xy=r*n.xy;
    // Table-space key and a broad reflection on upward-facing bevels.
    float sheen=max(0.,dot(n,vec3(-.24,-.28,.93)));
    sheen*=sheen;
    brightness=.796+dot(n,vec3(-.141,.104,.185))+.091*sheen*sheen;
    // Occlusion follows the actual lower bevel during rolls. Let the
    // moving tile and the exposed edge of a stacked kan clear the felt.
    brightness*=.85+.15*smoothstep(0.,.37,p.z+item.z/item.x);
    // Amber resin wraps the back edge. Keep that seam on the same side
    // when a concealed cap becomes a real back during the winning flip.
    float wall=smoothstep(.76,.98,abs(s));
    float front=smoothstep(.03,.46,-s)*smoothstep(.12,.8,item.z);
    marker.xyz=vec3(s*motion.x>0.?1.-tex.y:tex.y,mix(front,-1.,wall),-2.);
   }
   if(id==35.)brightness*=mix(1.,.79+.215*faceUV.y,abs(s));
   // Shade the whole standing rack, including the bright ivory crown.
   // A face turned up on the table returns to the full reading light.
   vec2 light=(at.xy-vec2(-2.,2.1))*vec2(.053,.072);
   brightness*=1.-(.127+.075*min(1.,dot(light,light)))*smoothstep(.62,.96,s*s);
   brightness*=1.-.24*motion.y*motion.y;
   if(pos.w<.5)marker=vec4(tex.xy,item.w,motion.z);
  }
  p*=item.x;
  p.xy+=at.xy;
  if(pos.w>-.5)p.z+=item.z;
  gl_Position=projectTable(p);
  if(pos.w>-.5){
   vec2 cell=vec2(mod(id,16.),floor(id/16.));
   uv=(vec2(.5,1024.5)+cell*vec2(128.,170.)+faceUV*vec2(127.,169.))/vec2(2048.,3072.);
  }
 }
#ifdef VULKAN
 gl_Position.y=-gl_Position.y;
 gl_Position.z=(gl_Position.z+gl_Position.w)*.5;
#endif
}
