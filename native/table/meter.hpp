#pragma once

// Included inside namespace table after Mesh. One static indexed draw.
// Each profile runs from the foot of a part up to the edge of its lid.
// Consecutive sections can slope inward again to form recessed glass.
inline Mesh meter(){
 struct Section {
  float x,y,r,z; // half width, half height, corner radius, elevation
  unsigned rgb;
  float sheen=0; // signed response of the edge to light from the far left
 };
 Mesh m;
 auto paint=[](float x,float y,float z,int kind,int seat,unsigned rgb,float gain){
  auto channel=[&](int shift){return min(1.f,((rgb>>shift)&255u)*gain/255.f);};
  return V{x,y,z,float(kind),channel(16),channel(8),channel(0),float(seat)};
 };
 // Quarter-turn the local seat frame around the table. The near player's
 // outward direction is -Y. All wind glyphs stay in the observer's frame.
 const Pt right[]={{1,0},{0,1},{-1,0},{0,-1}};
 auto rotate=[&](int k,float x,float y){
  Pt a=right[k];
  return Pt{a.x*x-a.y*y,a.y*x+a.x*y};
 };
 auto part=[&](int k,float x,float y,int kind,initializer_list<Section> profile,
               int steps=3){
  // steps < 0 selects a circular profile with -steps samples.
  int n=steps<0?-steps:4*(steps+1);
  int prev=-1;
  for(auto &s:profile){
   int base=int(m.vertex.size());
   for(int i=0;i<n;i++){
    int corner=steps<0?0:i/(steps+1);
    float angle=steps<0?2*Pi*i/n:(corner+float(i%(steps+1))/steps)*Pi*.5f;
    float c=cosf(angle),d=sinf(angle);
    float u=steps<0?s.x*c:((corner==0||corner==3)?1.f:-1.f)*(s.x-s.r)+s.r*c;
    float v=steps<0?s.y*d:(corner<2?1.f:-1.f)*(s.y-s.r)+s.r*d;
    Pt at=rotate(k,x+u,y+v),normal=rotate(k,c,d);
    float gain=1+s.sheen*(.84f*normal.y-.54f*normal.x);
    m.add(paint(at.x,at.y,s.z,kind,k,s.rgb,gain));
   }
   if(prev>=0)for(int i=0;i<n;i++){
    int j=(i+1)%n;
    m.tri(prev+i,prev+j,base+j);
    m.tri(prev+i,base+j,base+i);
   }
   prev=base;
  }
  const Section &lid=*(profile.end()-1);
  Pt center=rotate(k,x,y);
  int hub=m.add(paint(center.x,center.y,lid.z,kind,k,lid.rgb,1));
  for(int i=0;i<n;i++)m.tri(hub,prev+i,prev+(i+1)%n);
 };
 auto glyph=[&](int seat,int kind,int slot,Pt center,int turn,float w,float h,float z){
  auto corner=[&](float u,float v){
   Pt p=rotate(turn,(u-.5f)*w,(.5f-v)*h);
   return V{center.x+p.x,center.y+p.y,z,float(kind),u,v,float(slot),float(seat)};
  };
  m.quad(corner(0,1),corner(1,1),corner(1,0),corner(0,0));
 };

 // Rubber foot, burnished bronze shoulder and a pine lacquer upper face.
 part(0,0,0,10,{
  {3.235f,3.235f,.61f,.004f,0x101d1c},
  {3.20f,3.20f,.59f,.033f,0x060b0c},
  {3.17f,3.17f,.57f,.105f,0x322519,.38f},
  {3.157f,3.157f,.56f,.138f,0x69482e,.32f},
  {3.105f,3.105f,.52f,.190f,0xac8456,.51f},
  {3.072f,3.072f,.49f,.198f,0x533a26,.22f},
  {3.038f,3.038f,.46f,.184f,0x0c1b16},
  {3.010f,3.010f,.44f,.186f,0x1d3930,.16f}
 },5);

 // Recess the green glass below a narrow, turned copper collar.
 part(0,0,0,10,{
  {1.665f,1.665f,0,.188f,0x080e10},
  {1.633f,1.633f,0,.228f,0x463428,.52f},
  {1.597f,1.597f,0,.266f,0xe1b576,.42f},
  {1.555f,1.555f,0,.266f,0xb1864d,.33f},
  {1.524f,1.524f,0,.226f,0x322a22,-.59f},
  {1.507f,1.507f,0,.229f,0x061719},
  {1.481f,1.481f,0,.244f,0x255451,.37f},
  {1.452f,1.452f,0,.246f,0x0a2c2a,.30f}
 },-64);
 part(0,0,.081f,10,{{1.09f,.012f,.009f,.251f,0x54726a}},1);
 for(int i=0;i<3;i++)glyph(0,22,i,{(i-1)*.77f,.53f},0,.745f,.745f,.256f);
 glyph(0,24,0,{-.625f,-.55f},0,.61f,.61f,.256f);
 for(int i=0;i<2;i++)glyph(0,23,i,{.063f+.566f*i,-.55f},0,.52f,1.02f,.256f);

 for(int k=0;k<4;k++){
  // One copper rim joins the wind key to its own score. In each seat's
  // frame the rim ends at x=1.425, leaving .25 of lacquer to the next rim.
  constexpr float row=-2.19f,windX=-2.165f,scoreX=-.20f;
  part(k,-.64f,row,10,{
   {2.065f,.515f,.151f,.188f,0x081312},
   {2.046f,.496f,.132f,.224f,0x694e32,.30f},
   {2.035f,.485f,.121f,.242f,0xbd9863,.36f},
   {2.011f,.461f,.097f,.242f,0x8f693e,.29f},
   {1.996f,.446f,.082f,.207f,0x030a09},
   {1.985f,.435f,.071f,.214f,0x081611}
  });
  part(k,windX,row,13,{
   {.419f,.419f,.098f,.218f,0x63211b},
   {.402f,.402f,.081f,.250f,0xd33523,.18f}
  });
  glyph(k,21,0,rotate(k,windX,row),0,.73f,.73f,.258f);

  // The far seat's centre turns with its housing, but its digits read
  // left to right. The shader centres short scores along the same axis.
  const Pt p=rotate(k,scoreX,row);
  const int turn=k==2?0:k;
  for(int i=0;i<6;i++){
   Pt offset=rotate(turn,(i-2.5f)*.46f,0);
   glyph(k,20,i,{p.x+offset.x,p.y+offset.y},turn,.43f,.84f,.224f);
  }

  // Black trough remains visible when the declaration stick is absent.
  part(k,0,-2.858f,10,{
   {1.366f,.150f,.145f,.188f,0x506858,.34f},
   {1.344f,.134f,.131f,.218f,0x243a31},
   {1.307f,.117f,.113f,.194f,0x060c0d}
  });
  part(k,0,-2.858f,12,{
   {1.205f,.099f,.065f,.197f,0x9a835e},
   {1.205f,.099f,.065f,.257f,0xd9c298,.14f},
   {1.184f,.081f,.052f,.282f,0xfff5dc,.067f}
  });
  part(k,0,-2.858f,12,{{.077f,.077f,0,.289f,0xd82a19}},-16);
  // Twin amber lenses flank the stick even when a negative score is red.
  for(int sign:{-1,1}){
   float x=sign*2.015f;
   part(k,x,-2.858f,10,{
    {.594f,.137f,.106f,.188f,0x395345,.31f},
    {.573f,.120f,.089f,.213f,0x050c0d}
   });
   part(k,x,-2.858f,11,{
    {.550f,.105f,.075f,.217f,0xea7510},
    {.517f,.080f,.050f,.239f,0xffd763}
   });
  }
 }
 // Four quiet brass corners give an armed drag a destination. No dummy
 // tile is added to the river, and the guide never changes hit testing.
 for(int k=0;k<4;k++){
  auto tip=[&](float x,float y){
   Pt point=rotate(k,x,y);
   return paint(point.x,point.y,.018f,25,0,0xffdf91,1.f);
  };
  m.quad(tip(.185f,.389f),tip(.47f,.389f),tip(.47f,.47f),tip(.185f,.47f));
  m.quad(tip(.389f,.185f),tip(.47f,.185f),tip(.47f,.389f),tip(.389f,.389f));
 }
 return m;
}
