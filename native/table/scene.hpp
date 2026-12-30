#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <cmath>
#include <stdexcept>
#include <string>
#include <vector>

namespace table {
using namespace std;
inline void require(bool ok,const char *what){ if(!ok)throw runtime_error(what); }
constexpr int TW=2048,TH=3072,MAX_TILES=256;
constexpr float Pi=3.14159265f;
// The vertex projection and the inverse ray on the felt both use this lens.
// The eye is at (0, -Focal * EyeSin, Focal * EyeCos). The screen centre
// of the table stays fixed when the eye moves forward and down.
constexpr float Focal=68.5f,EyeSin=.65f,EyeCos=0.759934208f;
constexpr float HandPitch=-0.707584437f; // -asin(EyeSin)
// The side players hold their tiles angled slightly towards themselves.
// The bottom bevel remains planted and the amber cap faces the table.
constexpr float rackPitch(int seat){return Pi*.5f-((seat&1)?.14f:0.f);}
struct Pt {float x,y;};
struct World {float x,y,z;};
// Shell vertices reuse u, light and pad for the local surface normal.
struct V {float x,y,z,kind,u,v,light,pad=0;};
struct Instance {
 float x,y,ca,sa,scale,face,z,marker;
 float rollCos=1,rollSin=0,accent=1,pitch=0;
 // Same order as table.vert. The centre follows the support distance of
 // the rotated box so z is always additional clearance above the felt.
 World world(float u,float v,float t) const {
  const float c=cosf(pitch),s=sinf(pitch);
  const float dx=rollCos*u+rollSin*(t-.31f);
  const float depth=rollCos*(t-.31f)-rollSin*u;
  const float dy=c*v+s*depth;
  const float support=.31f*abs(rollCos)+.5f*abs(rollSin);
  const float dz=-s*v+c*depth+.66f*abs(s)+support*abs(c);
  return {x+scale*(ca*dx-sa*dy),y+scale*(sa*dx+ca*dy),z+scale*dz};
 }
};
enum Zone { Hand, River, Open };
struct Anchor {
 Zone zone;
 int seat,slot;
 bool draw=false,called=false;
};
struct FrameInfo {
 int drawnSeat=-1,event=0,actor=-1;
 bool fast=false,tsumogiri=false;
 int dragPx=0;
 int winners=0;
 bool replay=false,finish=false;
 int winner(int seat) const {return winners>>(seat*2)&3;}
};
// Six 16-byte vectors, shared by Vulkan push constants and GLES uniforms.
// Each six-character score is packed left to right, one nibble per glyph.
struct Push {
 float sx,sy,offset,meterSize; // Zero during a win or draw.
 int digits[4]{},seat[4]{},round[4]{};
 float landing[4]{}; // Centre and size in table units. Zero when unarmed.
 float lens[4]{EyeSin,EyeCos,Focal,0}; // Last component is the square felt half-side.
 void meterSeat(int k,int score,int dealer,int active,int sticks){
  string str=to_string(clamp(score,-99999,999999));
  digits[k]=0;
  for(unsigned i=0;i<str.size();i++)
   digits[k]|=(str[i]=='-'?10:str[i]-'0')<<(4*i);
  seat[k]=((4+k-dealer)&3)|(k==active?4:0)|((sticks>>k&1)<<3)
          |(int(str.size())<<4)|(score<0?128:0);
 }
};
static_assert(sizeof(Push)==96);
struct Range {uint32_t first,count;};
struct Mesh {vector<V> vertex; vector<uint16_t> element;
 int add(V a){vertex.push_back(a);return (int)vertex.size()-1;}
 void tri(int a,int b,int c){for(int i:{a,b,c})element.push_back((uint16_t)i);}
 void quad(V a,V b,V c,V d){int i=add(a);add(b);add(c);add(d);tri(i,i+1,i+2);tri(i,i+2,i+3);}
};
#include "meter.hpp"
inline Mesh sheet(int kind){
 Mesh m;
 m.quad({-1,-1,0,float(kind),0,1,1},{1,-1,0,float(kind),1,1,1},{1,1,0,float(kind),1,0,1},{-1,1,0,float(kind),0,0,1});
 return m;
}
inline vector<Pt> rim(float inset,float radius,int segments){
 vector<Pt> q;
 for(int corner=0;corner<4;++corner){
  float u=(corner==0||corner==3)?1.f:-1.f, v=corner<2?1.f:-1.f;
  for(int j=0;j<=segments;j++){
   float a=(corner+float(j)/max(segments,1))*Pi*.5f;
   q.push_back({u*(.5f-inset-radius)+radius*cosf(a),v*(.66f-inset-radius)+radius*sinf(a)});
  }
 }
 return q;
}
inline Mesh body(bool rounded){
 Mesh m;
 vector<vector<Pt>> rings;
 vector<float> zs;
 if(rounded){
  rings={rim(.027f,.058f,3),rim(0,.085f,3),rim(0,.085f,3),rim(.031f,.054f,3)};
  zs={0,.03f,.585f,.62f};
 }else{
  rings={rim(0,0,0),rim(0,0,0)};zs={0,.62f};
 }
 const int n=(int)rings.back().size();
 auto top=[](Pt p){return V{p.x,p.y,.62f,0,p.x+.5f,.5f-p.y/1.32f,1};};
 if(rounded){
  m.add(top({0,0}));for(auto p:rings.back())m.add(top(p));
  for(int i=0;i<n;i++)m.tri(0,i+1,(i+1)%n+1);
 }else{
  auto& r=rings.back();m.quad(top(r[0]),top(r[1]),top(r[2]),top(r[3]));
 }
 // Reverse winding and mirror the back so a concealed discard can roll
 // through 180 degrees without opening a hole in its bevelled shell.
 const int base=m.add({0,0,0,2,.5f,.5f,1});
 for(auto p:rings.front())m.add({p.x,p.y,0,2,.5f-p.x,.5f-p.y/1.32f,1});
 for(int i=0;i<n;i++)m.tri(base,base+(i+1)%n+1,base+i+1);
 for(int z=0;z+1<(int)zs.size();z++)for(int i=0;i<n;i++){
  int j=(i+1)%n;
  float x=rings[z][j].x-rings[z][i].x,y=rings[z][j].y-rings[z][i].y;
  // Cross the rim tangent with the ascending edge. The two bevels
  // have different slopes and follow the tile when it rolls or stands.
  float dx=rings[z+1][i].x-rings[z][i].x,dy=rings[z+1][i].y-rings[z][i].y;
  float dz=zs[z+1]-zs[z];
  float nx=y*dz,ny=-x*dz,nz=x*dy-y*dx;
  float inv=1.f/sqrtf(nx*nx+ny*ny+nz*nz);
  auto side=[&](int k,int l){Pt p=rings[k][l];return V{p.x,p.y,zs[k],1,nx*inv,1-zs[k]/.62f,ny*inv,nz*inv};};
  m.quad(side(z,i),side(z,j),side(z+1,j),side(z+1,i));
 }
 return m;
}

struct Reader {
 const int *p,*end;
 int next(){ require(p<end,"incomplete table frame");return *p++; }
 int count(int max){int n=next();require(n>=0 && n<=max,"invalid tile count");return n;}
 vector<int> list(int limit){
  int n=count(limit);
  require(end-p>=n,"missing tiles");
  vector<int> tiles(p,p+n);p+=n;return tiles;
 }
};
struct Meld {
 vector<int> tiles;
 int sideways,stacked;
 // A raised kan projects sideways on the two short walls. Its own lane
 // includes space for that overhang, even in the middle of a long rack.
 float overhang() const {return stacked>=0?.34f:0.f;}
 float span() const {return tiles.size()-(stacked>=0)+(sideways>=0?.32f:0.f)+overhang();}
};
struct Seat {
 vector<int> hand,river;
 int riichi;
 vector<Meld> melds;
 void read(Reader &r){
  hand=r.list(14);river=r.list(36);riichi=r.next();
  int n=r.count(4);
  while(n--)melds.push_back({r.list(4),r.next(),r.next()});
 }
};
inline int face(int tile){
 if(tile<0 || tile>=136)return 35;
 if(tile==16)return 27;
 if(tile==52)return 36;
 if(tile==88)return 37;
 int type=tile/4;
 if(type==32)return 34;
 if(type==33)return 33;
 return type+(type>=27);
}

struct Scene {
 // Keep the screen-space size and baseline of our front-facing hand
 // independent of the table zoom. Only the playing surface moves closer.
 static constexpr float viewHeight=18.62f,handRatio=viewHeight/22.f;
 static constexpr float centerLift=1.55f;
 // Leave room for the three larger discard rows and keep the bezel
 // close to its previous on-screen width.
 static constexpr float meterScale=.81f;
 static constexpr float railWidth=.81f;
 float sideRadius;
 const uint8_t* pixels;
 vector<Instance> inst;
 vector<Anchor> anchors;
 // On a win the closed rack is needed again for an explicit replay, even
 // after its last live frame has been discarded by the animation clock.
 array<Instance,MAX_TILES> standing{};
 FrameInfo info;
 Mesh mesh;
 array<Range,4> ranges;
 bool showMeter=true;
 Push camera{};
 float unit,cx,cy;
 vector<float> result;
 void append(int id,const Mesh &m){
  ranges[id]={(uint32_t)mesh.element.size(),(uint32_t)m.element.size()};
  int off=mesh.vertex.size();
  for(auto i:m.element)mesh.element.push_back(off+i);
  mesh.vertex.insert(mesh.vertex.end(),m.vertex.begin(),m.vertex.end());
 }
 explicit Scene(const uint8_t* tex):pixels(tex){
  append(0,sheet(-2));append(1,sheet(-1));append(2,body(true));append(3,meter());
  inst.reserve(MAX_TILES);anchors.reserve(MAX_TILES);
 }
 // Match table.vert, including parallax at the outer edge of a raised tile.
 Pt project(float x,float y,float z) const {
  float u=Focal*unit/(Focal+EyeSin*y-EyeCos*z);
  return {cx+x*u,cy-(EyeCos*y+EyeSin*z)*u};
 }
 void add(Anchor anchor,float x,float y,int rot,float scale,int tile,float z=0,int marker=0,
          int hit=-1,float pitch=0){
  float a=rot*.5f*Pi;
  anchors.push_back(anchor);
  // The amber back faces local +Y, towards the table centre. Never pass
  // a concealed opponent value to either renderer, even on a bad frame.
  const bool concealed=anchor.zone==Hand&&anchor.seat!=0&&!info.winner(anchor.seat);
  inst.push_back({x,y,cosf(a),sinf(a),scale,float(concealed?35:face(tile)),z,float(marker)});
  inst.back().pitch=pitch;
  if(hit<0)return;
  float *box=result.data()+hit;
  box[0]=box[1]=1e6f;box[2]=box[3]=-1e6f;
  for(float u:{-.5f,.5f})for(float v:{-.66f,.66f})for(float t:{0.f,.62f}){
   const auto q=inst.back().world(u,v,t);
   Pt p=project(q.x,q.y,q.z);
   // A thick shell viewed from the side reaches behind its neighbour.
   // Touch boundaries belong to the front, never to that hidden side.
   if(pitch!=HandPitch||t>0){
    box[0]=min(box[0],p.x);box[2]=max(box[2],p.x);
   }
   box[1]=min(box[1],p.y);box[3]=max(box[3],p.y);
  }
 }
 // Position the face at a fixed camera depth. Both in-plane axes then have
 // constant magnification across all fourteen tiles. This is the same solid
 // as a discard, with a real back, lit crown and a shadow on the near rail.
 static constexpr float frontDepth=Focal-13.f,frontBottom=-centerLift-10.05f*handRatio,raise=.29f;
 void foreground(Anchor key,float x,float width,int tile,bool selected){
  const float inv=frontDepth/Focal,scale=width*inv;
  const float up=(frontBottom+.66f*width)*inv+(selected?raise*scale:0);
  const float depth=frontDepth-Focal+.31f*scale; // centre, behind the face
  const float support=(.66f*EyeSin+.31f*EyeCos)*scale;
  const float y=EyeCos*up+EyeSin*depth,z=EyeSin*up-EyeCos*depth-support;
  int hit=12+4*key.slot;
  add(key,x*inv,y,0,scale,tile,z,selected?2:0,hit,HandPitch);
  // Keep the full unraised area live for a confirming second tap.
  result[hit+3]=cy-frontBottom*unit;
 }
 void rack(int k,const Seat &s,float aspect,int selected,int drawn,bool laid=false){
  // Each seat has its own local horizontal axis; melds occupy its right edge.
  const float a=k*.5f*Pi,ca=cosf(a),sa=sinf(a);
  const bool self=k==0,side=k%2;
  const bool front=self&&!laid;
  // Use a single physical scale for all opponents. The camera alone makes
  // the far wall smaller. Reserve the HUD tray above either short side.
  const float wallLimit=min(12.84f,7.68f*aspect);
  const float limit=self?(laid?14.4f:18.04f)*handRatio*aspect:wallLimit;
  const float radius=side?sideRadius:8.64f;
  if(info.winner(k))drawn=int(s.hand.size())-1;
  else if(!self)drawn=info.drawnSeat==k?int(s.hand.size())-1:-1;
  // Reserve the draw slot even while waiting. Every meld consumes three
  // hand slots, including quads with a fourth tile on the side or on top.
  constexpr float pitch=1.018f,wallGap=.18f;
  const float gap=self?.29f:wallGap;
  const int slots=max(14-3*int(s.melds.size()),int(s.hand.size()));
  float meld=0;
  for(const auto &m:s.melds)meld+=m.span()*pitch+.19f;
  // Compact melds stay flush right while the closed hand starts at the
  // left edge. Wide open kans may need a smaller scale to fit the table.
  const float span=(front?14*pitch:max(14*pitch,slots*pitch+meld))+gap;
  float scale=min(self?(laid?1.35f:2.84f*handRatio):1.f,limit/span);
  const float edge=span*scale*.5f;
  // A reserved draw lies at opposite ends of the two side walls. Centre
  // the thirteen occupied slots instead, including while the draw is out.
  // With an open set the empty slot is already inside the occupied lane.
  const bool fullWall=side&&s.melds.empty();
  const float inset=fullWall?.5f*(pitch+gap):k==2&&s.melds.empty()?.15f:0;
  // Give the high draw clearance under the menu keys without translating
  // any of the other thirteen tiles when it arrives.
  const float drawGap=fullWall?.105f:gap;
  auto put=[&](Anchor key,float u,float v,int r,float sz,int tile,float z=0,float lean=0){
   const int hit=key.zone==Hand&&self?12+4*key.slot:-1;
   add(key,u*ca-v*sa,u*sa+v*ca,k+r,sz,tile,z,laid&&key.draw?1:0,hit,lean);
  };
  const float baseline=self?(laid?-10.38f:-10.12f):-(side?radius:8.98f)-.31f*scale;
  for(int i=0;i<int(s.hand.size());++i){
   float x=-edge+((i+.5f)*pitch+(i==drawn?drawGap:0)+inset)*scale;
   if(fullWall)x-=(laid?.075f:.40f)*sa;
   Anchor key{Hand,k,i,i==drawn};
   if(front)foreground(key,x,scale,s.hand[i],i==selected);
   else if(laid)put(key,x,baseline+.66f*scale,0,scale,s.hand[i]);
   else put(key,x,-radius,0,scale,s.hand[i],0,rackPitch(k)-(info.winner(k)?Pi:0));
  }
  // Only the closed foreground hand is magnified. Anchor its open sets
  // at the right end of the rack, but size them like a full opponent rack
  // on the felt. Perspective alone makes the nearer tiles look larger.
  float right=edge;
  if(front){
   // Keep the open sets close to the side racks on extra-wide screens.
   right=min(14.2f,right*(Focal+EyeSin*baseline)/Focal);
   scale=min(1.f,wallLimit/(14*pitch+wallGap));
  }
  float x=right-meld*scale;
  for(auto it=s.melds.rbegin();it!=s.melds.rend();++it){
   const int base=4*int(it.base()-s.melds.begin()-1);
   x+=.19f*scale;
   for(int i=0;i<int(it->tiles.size());++i){
    if(i==it->stacked)continue;
    bool call=i==it->sideways;
    const float margin=call?it->overhang()*scale*pitch:0;
    const float before=k==3?margin:side?0.f:.5f*margin;
    x+=before;
    float width=(call?1.32f:1.f)*scale*pitch;
    const float u=x+width*.5f,v=baseline+(call?.5f:.66f)*scale;
    put({Open,k,base+i,false,call},u,v,call,scale,it->tiles[i]);
    if(call&&it->stacked>=0&&it->stacked<int(it->tiles.size())){
     // Step the upper tile away from the eye to expose the lower face.
     // Retain most of the physical support under the upper tile. The
     // remaining parallax fits in the space reserved on the far side.
     const float h=.62f*scale,eyeU=-Focal*EyeSin*sa;
     const float maxShift=(side?.315f:.16f)*scale;
     const float shift=clamp((eyeU-u)*h/(Focal*EyeCos-h),-maxShift,maxShift);
     put({Open,k,base+it->stacked},u+shift,v+(self?.28f:-.18f)*scale,1,scale,it->tiles[it->stacked],h);
    }
    x+=width+margin-before;
   }
  }
 }
 // Three six-tile rows at a fixed scale. In local coordinates the empty
 // corner to our right is bounded by the next seat's first column and rack.
 static constexpr float riverFirst=4.075f,rowPitch=1.35f,colPitch=1.026f;
 static constexpr float outer=7.22f,riverSize=outer/(riverFirst+.66f+2*rowPitch);
 void river(int k,const Seat &seat,int recent,float right,int preview=0){
  const float angle=k*.5f*Pi,ca=cosf(angle),sa=sinf(angle);
  const int count=int(seat.river.size());
  // Guarantee space for a sideways declaration without moving earlier tiles.
  const int extension=clamp(int((right-3.40f)/colPitch),2,4);
  const int folded=18+extension,remaining=count-folded;
  // Compensate for parallax between a small return and the full-height
  // third row. The final short row also stays clear of a sideways tile.
  constexpr float foldEdge=riverFirst+2*rowPitch-.95f,foldSpace=foldEdge-3.56f;
  int columns=extension;
  float scale=1.f;
  // Keep the third row (including its extension) untouched. Only the
  // return rows in a crowded corner may need smaller tiles or more columns.
  if(remaining>0&&(remaining>2*columns||right<3.44f+columns*colPitch+.30f)){
   scale=0;
   for(int cols=1;cols<=remaining;cols++){
    int lines=(remaining+cols-1)/cols;
    float fit=min({1.f,(right-3.74f)/(cols*1.05f+.32f),foldSpace/(lines*1.40f)});
    if(fit>scale){scale=fit;columns=cols;}
   }
  }
  // Up through the extension, placing one more tile never changes an
  // existing row. Do not predict the rare reflow of a filled outer corner.
  const bool hint=preview!=0&&count<folded;
  for(int i=0;i<count+int(hint);i++){
   bool turned=i==count?preview==2:i==seat.riichi;
   int start=i<folded?min(i/6,2)*6:folded+(i-folded)/columns*columns;
   float shift=turned?.16f:(seat.riichi>=start&&seat.riichi<i?.32f:0.f);
   float x,y,sz=riverSize;
   if(i<folded){
    x=(i-start-2.5f)*colPitch+shift;
    y=-(riverFirst+rowPitch*(start/6));
   }else{
    int line=(i-folded)/columns;
    if(scale==1.f){
     x=3.44f+.5f+(i-start)*colPitch+shift;
     y=-(riverFirst+rowPitch*(1-line));
    }else{
     x=3.74f+(.5f+(i-start)*1.05f+shift)*scale;
     y=-foldEdge+(.66f+line*1.40f)*scale;
     sz*=scale;
    }
   }
   if(i==count){
    camera.landing[0]=x*riverSize;
    camera.landing[1]=y*riverSize;
    camera.landing[2]=sz*(turned?1.32f:1.f);
    camera.landing[3]=sz*(turned?1.f:1.32f);
    break;
   }
   add({River,k,i},(x*ca-y*sa)*riverSize,(x*sa+y*ca)*riverSize,
       k+turned,sz,seat.river[i],0,i==recent?1:0,i==recent?int(result.size())-4:-1);
  }
 }
 void update(int w,int h,const int* data,size_t len){
  Reader r{data,data+len};
  int selected=r.next(),drawn=r.next(),last=r.next(),index=r.next();
  r.list(5); // Indicators stay in the wire format. The HUD owns the tray.
  Seat seats[4];
  for(auto &seat:seats)seat.read(r);
  info={};
  if(r.end-r.p>=5)info={r.next(),r.next(),r.next(),r.next()!=0,r.next()!=0};
  inst.clear();anchors.clear();
  unit=min(h/viewHeight,w/(viewHeight*4/3));
  const float aspect=w/(viewHeight*unit);
  cx=.5f*w;cy=.5f*h-centerLift*unit;
  // The near end of the rails projects farther out than the centre.
  // Reserve room for it and stop widening the table on long phones.
  const float halfView=cx/unit;
  sideRadius=min(12.15f,.72f*halfView);
  camera={2*Focal*unit/w,2*Focal*unit/h,1-2*cy/h,0};
  camera.lens[3]=min(15.5f,.804f*halfView-railWidth);
  // Public data only. Older motion fixtures have just the drag word.
  showMeter=r.end-r.p>=11;
  int preview=0;
  if(showMeter){
   int scores[4];
   for(int &value:scores)value=r.next();
   const int dealer=r.count(3),wind=r.count(3),hand=r.count(4);
   const int left=r.count(99),active=r.next(),flags=r.count(0x1ffff);
   showMeter=(flags&16)==0; // Empty centre during the seat settlement.
   if(!showMeter){
    // Only the published winning hands may reveal an opponent's faces.
    // Two bits per seat, in public result.wins order, starting at one.
    info.winners=(flags>>7)&255;
    info.replay=(flags&0x8000)!=0;
    info.finish=(flags&0x10000)!=0;
    selected=-1;
   }else if((flags&32)&&selected>=0)preview=(flags&64)?2:1;
   for(int k=0;k<4;k++)camera.meterSeat(k,scores[k],dealer,active,flags);
   camera.round[0]=11+wind;
   camera.round[1]=14+max(1,hand);
   camera.round[2]=left/10;
   camera.round[3]=left%10;
  }
  camera.meterSize=showMeter?meterScale:0.f;
  if(r.p<r.end)info.dragPx=max(0,r.next());
  const float nameX=min(.19f*w,cx-8.45f*unit-104.f*min(h/800.f,w/1600.f));
  // Keep the JNI hand offset at 12. [6] and [10] are the two rack axes
  // at y=0, [7] is the near edge of the last regular discard row.
  result={cx,cy+.05f*riverSize*unit,6.58f*meterScale*unit,6.95f*EyeCos*meterScale*unit,
          nameX,cy+5.456f*unit,cx+sideRadius*unit,project(0,-outer,0).y,
          .79f*w,cy-7.678f*unit,cx-sideRadius*unit,cy-.66f*unit};
  result.resize(12+4*seats[0].hand.size()+4,0);
  for(int k=0;k<4;k++){
   const size_t begin=inst.size();
   rack(k,seats[k],aspect,selected,drawn);
   if(info.winner(k)){
    require(inst.size()<=MAX_TILES,"too many winning tiles");
    copy(inst.begin()+begin,inst.end(),standing.begin()+begin);
    inst.resize(begin);anchors.resize(begin);
    rack(k,seats[k],aspect,selected,drawn,true);
   }
   river(k,seats[k],last==k?index:-1,7.86f,k==0?preview:0);
  }
  if(selected>=0&&selected<int(seats[0].hand.size())){
   auto kind=[](int slot){return slot==27?4:slot==36?13:slot==37?22:slot;};
   int match=kind(face(seats[0].hand[selected]));
   for(size_t i=0;i<inst.size();i++){
    auto &tile=inst[i];
    if(tile.marker==2&&info.dragPx>0){
     // Keep the hit region anchored to the rack even while the finger
     // carries its corresponding model over the near edge of the river.
     const float travel=clamp(info.dragPx*frontDepth/(unit*Focal)-raise*tile.scale,
                              0.f,1.65f*tile.scale);
     tile.y+=EyeCos*travel;
     tile.z+=EyeSin*travel;
    }
    if((anchors[i].zone==River||anchors[i].zone==Open)&&kind(int(tile.face))==match)
     tile.marker=tile.marker==1?4:3;
   }
  }
  require(inst.size()<=MAX_TILES,"too many tiles");
 }
};
}
