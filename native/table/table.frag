precision mediump int;
precision mediump float;
precision mediump sampler2D;
#ifdef VULKAN
layout(push_constant) uniform Camera { layout(offset=80) highp vec4 lens; };
layout(set=0,binding=0) uniform sampler2D atlas;
layout(location=0) in highp vec2 uv;
layout(location=1) in mediump float brightness;
layout(location=2) in mediump vec4 marker;
#else
uniform highp vec4 lens;
uniform sampler2D atlas;
in highp vec2 uv;
in mediump float brightness;
in mediump vec4 marker;
#endif
layout(location=0) out vec4 color;
// The two shadow projections in table.vert both use this rounded footprint.
float tileDistance(vec2 p){
 vec2 q=abs(p-.5)-vec2(.307,.329);
 return length(max(q,0.))+min(max(q.x,q.y),0.)-.055;
}
// Two bands of grain along a gently bowed cut. Interpolate adjacent
// fibres in pairs, without another sampler or a screen-space noise pass.
float walnut(highp float along,highp float across,float px){
 highp float cut=across+.063*sin(.52*along+1.71*across)
                       +.019*sin(1.31*along+4.26*across);
 highp vec2 p=vec2(4.7,23.9)*cut+vec2(.015,.087)*along;
 highp vec4 f=fract((floor(p).xyxy+vec4(0.,0.,1.,1.))*.1031);
 f*=f+19.19;
 f=fract(2.*f*f);
 vec2 t=fract(p);
 vec2 stripe=mix(f.xy,f.zw,t*t*(3.-2.*t))-.5;
 float rings=.024*sin(cut*13.7+.16*along);
 return rings+.097*stripe.x+(.153-1.3*px)*stripe.y;
}
// A shallow, out-of-focus view past the bevel. Light through the screens
// at either end of the room falls off into the shadow under the table.
vec3 room(vec2 screen){
 float x=abs(screen.x),y=screen.y+.12*screen.x;
 float window=smoothstep(.06,.7,y);
 float light=.5+.5*cos(75.*x+1.7*y);
 float post=smoothstep(.91,.98,x);
 vec3 shade=mix(vec3(.041,.039,.032),vec3(.083,.130,.114),window);
 shade+=window*post*(.45+.55*light)*vec3(.143,.094,.041);
 return shade+vec3(.167,.104,.045)*post*(1.-smoothstep(.0,.18,abs(y-.54)));
}
// Reconstruct a point on the felt from the same camera used for the tiles.
// Rail mitres and the four joints of the lifting panel share its vanishing point.
vec3 tabletop(highp vec2 texel,highp vec2 footprint){
 highp vec2 screen=(texel-.5)/vec2(2047.,1023.)*vec2(2.,-2.)+vec2(-1.,1.);
 highp vec2 ray=(screen-vec2(0.,marker.z))/marker.xy;
 highp vec2 pt=ray*vec2(lens.y,1.)*(lens.z/(lens.y-lens.x*ray.y));
 float px=clamp(footprint.y*(2.*lens.z/1023.)/marker.y,.008,.065);
 vec2 extent=vec2(lens.w);
 highp vec2 wall=extent-abs(pt);
 highp vec2 corner=vec2(.49)-wall;
 highp float edge=.49-length(max(corner,0.))-min(max(corner.x,corner.y),0.);
 bool apron=pt.y < -lens.w && abs(pt.x)<lens.w+.81;
 if(edge<-.91&&!apron)return room(screen);
 vec3 cloth=textureLod(atlas,uv,0.).rgb;
 // Follow the oblique window light already baked into the baize in
 // tools/art/cloth.cjs. Blur the panes into one another toward the seats.
 vec2 local=pt/extent;
 float across=dot(screen,vec2(.735,-.235));
 vec3 pane=(across+vec3(.665,.508,.345))*vec3(6.1,7.8,5.9);
 vec3 wash=max(1.-pane*pane,0.);
 float sun=dot(wash*wash,vec3(1.,.72,.46))*smoothstep(-.74,.63,local.y);
 // The baked pine gradient adds 23 red levels per 53 green. Removing it
 // isolates the fibres for a little extra relief in the grazing light.
 float nap=cloth.r-.434*cloth.g+.042;
 cloth+=nap*(.31+.46*sun);
 float falloff=dot(local,local);
 vec2 lamp=local*vec2(1.19,1.075)+vec2(.098,-.079);
 float pool=1.-smoothstep(.04,1.21,dot(lamp,lamp));
 cloth*=vec3(1.,.994,.912)*(.914-.14*falloff+.185*pool);
 cloth+=vec3(.014,.009,.002)*pool+vec3(.068,.047,.011)*sun;
 cloth*=.71+.29*smoothstep(.0,.85,edge);
 // Rubber foot and the cast shadow of the raised bezel. Do not leave a
 // dark square behind when the meter is removed during settlement.
 if(brightness>.5&&max(abs(pt.x),abs(pt.y))<3.84){
  vec2 q=abs(pt/brightness-vec2(.038,-.073))-vec2(2.625);
  float d=length(max(q,0.))+min(max(q.x,q.y),0.)-.61;
  cloth*=.41+.38*smoothstep(-.035,.124,d)+.21*smoothstep(-.08,.47,d);
 }
 highp vec2 panel=abs(pt)-8.18;
 float splice=abs(panel.x-panel.y)*.70710678;
 float joint=max(panel.x,panel.y);
 // The lid has a shadow-side kerf with a narrow lit return.
 float line=min(abs(joint),max(splice,-min(panel.x,panel.y)));
 cloth*=1.-.25*(1.-smoothstep(.005,.023+px,line));
 cloth+=vec3(.032,.048,.059)*(1.-smoothstep(0.,.024+px,abs(joint-.053)));
 if(edge>px)return cloth;
 // Separate cuts of walnut meet at the mitres. A narrow routed shoulder,
 // polished crown and dark outside return keep the rail solid at a glance.
 highp float u=-edge;
 float side=step(wall.x,wall.y);
 float facing=mix(sign(pt.y),-sign(pt.x),side);
 highp float axis=mix(pt.x,pt.y,side)+6.7*side+3.1*facing;
 float grain=walnut(axis,u,px);
 vec3 rail=vec3(.435,.244,.139)+vec3(1.,.72,.46)*grain;
 rail*=1.+.079*facing+.065*(local.y-local.x)-.057*falloff;
 rail+=vec3(.083,.055,.026)*sun;
 // Shadow under the inner rebate, a narrow reflection on its rounded
 // shoulder and a shallow routed step before the broad flat face.
 rail*=.29+.71*smoothstep(.014,.13,u);
 rail+=vec3(.299,.218,.138)*(.73-.36*facing)*(1.-smoothstep(.004,.034+px,abs(u-.13)));
 rail*=1.-.38*(1.-smoothstep(.003,.024+px,abs(u-.223)));
 rail+=vec3(.096,.065,.039)*(1.-smoothstep(.0,.035+px,abs(u-.263)));
 rail*=1.-.52*smoothstep(.61,.79,u);
 rail+=vec3(.188,.137,.079)*(.69+.31*facing)*(1.-smoothstep(0.,.062,abs(u-.605)));
 float join=wall.x-wall.y;
 rail*=1.-.62*(1.-smoothstep(.011,.035+px,abs(join)));
 rail+=vec3(.132,.094,.054)*(1.-smoothstep(.0,.042+px,abs(join-.059)));
 if(u>.73){
  // The near cushion has a visible vertical apron below its rounded lip.
  // The far and side bevels open straight onto the softly lit room.
  vec3 outside;
  if(apron){
   float drop=u-.81;
   outside=(vec3(.182,.091,.048)+grain*vec3(.40,.275,.164))*
           (.76-.35*smoothstep(.12,.91,drop));
   outside*=.44+.56*smoothstep(.012,.18,drop);
   outside+=vec3(.081,.048,.021)*(1.-smoothstep(.0,.05+px,abs(drop-.17)));
  }else outside=room(screen);
  rail=mix(rail,outside,smoothstep(.81-px,.81+px,u));
 }
 return mix(rail,cloth,smoothstep(-px,px,edge));
}
void main(){
 // The first 1024 rows contain the felt. The next three rows of cells
 // contain all tile faces, including the three red fives and back #35.
 highp vec2 texel=uv*vec2(2048.,3072.);
 highp vec2 footprint=fwidth(texel);
 if(marker.w< -1.5){
  vec3 rgb=marker.rgb;
  if(marker.w< -2.5){
   // Signed distance keeps Chinese strokes legible on the far bevel.
   highp float dist=(textureLod(atlas,uv,0.).g*255.-128.)/6.;
   float ink=clamp(.5+dist/max(fwidth(dist),.7),0.,1.);
   vec3 glass=brightness>2.5?vec3(.039,.173,.165):
              brightness>1.5?vec3(.828,.207,.137):
              brightness>.5?vec3(.147,.252,.254):vec3(.031,.086,.067);
   rgb=mix(glass,rgb,ink);
  }
  color=vec4(rgb,1.);
  return;
 }
 if(marker.w<-.5){
  color=vec4(tabletop(texel,footprint),1.);
  return;
 }
 if(marker.z<-.5&&marker.z>-1.5){
  float soft=1.-smoothstep(-.118,.164,tileDistance(marker.xy));
  float contact=1.-smoothstep(-.012,.066,tileDistance(uv));
  float opacity=(.368+.072*brightness)*soft*marker.w+.534*contact*smoothstep(.58,1.,marker.w);
  color=vec4(.003,.012,.016,opacity);
  return;
 }
 bool cap=texel.y<1534.;
 bool back=cap&&texel.y>=1364.&&texel.x>=384.&&texel.x<512.;
 vec4 pixel;
 if(cap&&!back&&max(footprint.x,footprint.y)>2.45){
  // Small bamboo strokes and pin circles can be narrower than a pixel.
  // Bound the four taps to the face even when the tile turns edge-on.
  highp vec2 cell=floor((texel-vec2(0.,1024.))/vec2(128.,170.));
  highp vec2 origin=vec2(.5,1024.5)+cell*vec2(128.,170.);
  highp vec2 radius=min(footprint*.225,vec2(3.));
  highp vec2 lo=max(texel-radius,origin)/vec2(2048.,3072.);
  highp vec2 hi=min(texel+radius,origin+vec2(127.,169.))/vec2(2048.,3072.);
  pixel=.25*(textureLod(atlas,lo,0.)+textureLod(atlas,hi,0.)+
             textureLod(atlas,vec2(lo.x,hi.y),0.)+textureLod(atlas,vec2(hi.x,lo.y),0.));
 }else{
  pixel=textureLod(atlas,uv,0.);
 }
 vec3 rgb=pixel.rgb;
 vec2 faceOffset=abs(marker.xy-.5)*vec2(1.,1.32);
 float distanceToRim=min(.5-faceOffset.x,.66-faceOffset.y);
 if(back){
  // Rounded amber insert with a pressed shadow groove and its polished lip.
  vec2 t=(texel-vec2(384.5,1364.5))/vec2(127.,169.);
  vec2 q=abs(t-.5)*vec2(1.,1.32)-vec2(.38,.54);
  float edge=.12-length(max(q,0.))-min(max(q.x,q.y),0.);
  float aa=clamp(max(footprint.x,footprint.y)*.0039,.006,.053);
  float inset=1.-smoothstep(.006,.02+aa,abs(edge-.093));
  float lip=1.-smoothstep(.0,.023+aa,abs(edge-.065));
  rgb=mix(vec3(.762,.338,.069),vec3(1.,.698,.267),t.y);
  rgb*=.92+.08*smoothstep(.03,.16,edge)-.225*inset;
  rgb+=lip*vec3(.145,.132,.071);
 }else if(cap){
  // Roll the satin glaze into the bevel at a constant physical width
  // on both axes. The printed ink and red pips retain their contrast.
  float paper=smoothstep(.64,.93,min(rgb.r,min(rgb.g,rgb.b)));
  float rim=1.-smoothstep(.027,.104,distanceToRim);
  vec3 glaze=vec3(.989,.984,.965)-rim*rim*vec3(.071,.084,.104);
  rgb*=mix(vec3(1.),glaze,paper);
 }else if(marker.z< -1.5){
  // Soft reflected fill keeps the ivory crown distinct from the face.
  rgb=mix(rgb,vec3(1.,.975,.926),.24*(1.-smoothstep(2988.,3004.,texel.y)));
  float wall=max(-marker.y,0.),front=max(marker.y,0.);
  vec3 capTint=mix(vec3(1.,.729,.352),vec3(.948,.548,.147),smoothstep(.716,1.,marker.x));
  rgb=mix(rgb,capTint,wall*smoothstep(.678,.727,marker.x));
  rgb*=1.-.118*wall*(1.-smoothstep(.0,.047,abs(marker.x-.672)));
  rgb=mix(rgb,vec3(.80,.412,.083),front*smoothstep(.54,.67,marker.x));
  rgb+=vec3(.092,.075,.047)*front*(1.-smoothstep(.0,.12,abs(marker.x-.52)));
  color=vec4(rgb*brightness,1.);
  return;
 }
 rgb*=min(brightness,1.012);
 if(marker.z>.5){
  bool selected=marker.z>1.5&&marker.z<2.5;
  bool same=marker.z>2.5&&marker.z<3.5;
  // The most recent discard keeps its vermilion outer line even if
  // highlighted as a match. Leave the printed centre uncoloured.
  float ring=1.-smoothstep(.081,.114,distanceToRim);
  float inside=smoothstep(.041,.086,distanceToRim);
  vec3 accent=mix(vec3(.92,.277,.023),vec3(1.,.749,.139),inside);
  if(selected)accent=mix(vec3(.02,.62,.55),vec3(.36,1.,.88),inside);
  if(same)accent=vec3(1.,.734,.158);
  if(marker.z>3.5)accent=mix(accent,vec3(1.,.924,.595),inside);
  rgb=mix(rgb,accent,marker.w*ring);
 }
 color=vec4(rgb,pixel.a*(marker.z<.5?marker.w:1.));
}
