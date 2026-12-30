// Standalone on a build host: c++ -std=c++17 tests/motion.cpp -o /tmp/check-motion && /tmp/check-motion
#include "../motion.hpp"
#include <cassert>
#include <cstdio>

using namespace table;

struct State {
 vector<int> hand[4]={{53,53,8},{-1},{-1},{-1}};
 vector<int> river[4]={{},{52},{},{}};
 vector<Meld> melds[4];
 int sideways[4]={-1,-1,-1,-1};
 int selected=-1,drawn=0,last=1,fast=0,drag=0,tsumogiri=1,flags=-1;
 vector<int> encode() const {
  vector<int> data{selected,drawn==0?int(hand[0].size())-1:-1,last,int(river[last].size())-1,1,12};
  for(int k=0;k<4;k++){
   for(auto *group:{&hand[k],&river[k]}){
    data.push_back(int(group->size()));
    data.insert(data.end(),group->begin(),group->end());
   }
   data.insert(data.end(),{sideways[k],int(melds[k].size())});
   for(const auto &m:melds[k]){
    data.push_back(int(m.tiles.size()));
    data.insert(data.end(),m.tiles.begin(),m.tiles.end());
    data.insert(data.end(),{m.sideways,m.stacked});
   }
  }
  data.insert(data.end(),{drawn,drawn>=0?1:2,drawn>=0?drawn:last,fast,tsumogiri});
  if(flags>=0)data.insert(data.end(),{25000,25000,25000,25000,0,0,1,40,0,flags});
  data.push_back(drag);
  return data;
 }
};

static Pt projected(const Scene &s,const Instance &p,float u,float v,float t=.62f){
 auto point=p.world(u,v,t);
 return s.project(point.x,point.y,point.z);
}

static float trayRight(int w,int h){
 // Reserve the larger of the live tray and the review corner in Hud.kt.
 return max(.5f*w-.34f*h,.018f*w+min(.278f*w,.102f*h*408/94));
}

static Instance findTile(const Scene &s,Zone z,int seat,int slot){
 for(size_t i=0;i<s.inst.size();i++){
  auto key=s.anchors[i];
  if(key.zone==z&&key.seat==seat&&key.slot==slot)return s.inst[i];
 }
 assert(false);return {};
}

static void frontFace(const Scene &s,const Instance &p,int slot){
 assert(p.pitch==HandPitch&&p.z>1);
 const Pt tl=projected(s,p,-.5f,.66f),tr=projected(s,p,.5f,.66f);
 const Pt bl=projected(s,p,-.5f,-.66f),br=projected(s,p,.5f,-.66f);
 // A camera-parallel face has neither keystone distortion nor skew. This
 // is checked at both ends of the rack as well as on the centre tiles.
 assert(abs(tl.x-bl.x)<.001f&&abs(tr.x-br.x)<.001f);
 assert(abs(tl.y-tr.y)<.001f&&abs(bl.y-br.y)<.001f);
 assert(abs(bl.y-tl.y-1.32f*(tr.x-tl.x))<.002f);
 assert(projected(s,p,0,.66f,0).y<tl.y); // visible thickness above face
 int j=12+4*slot;
 assert(abs(tl.x-s.result[j])<.001f&&abs(br.x-s.result[j+2])<.001f);
 if(slot>0){
  assert(s.result[j]>s.result[j-2]);
  assert(abs(s.result[j+1]-s.result[13])<.001f);
 }
}

static void checkMelds(const Scene &s,int seat);
static void winnerBounds(State state,int seat,int w,int h);

static void stableRack(int w,int h,int seat,int groups,bool wide){
 State state;
 Motion clock;
 Scene s(nullptr);
 const int n=13-3*groups;
 if(seat==0)state.hand[2].assign(13,-1);
 auto &hand=state.hand[seat];
 hand.clear();
 for(int i=0;i<n;i++)hand.push_back(seat?-1:4*i);
 for(int i=0;i<groups;i++){
  int a=88+4*i;
  auto &melds=state.melds[seat];
  if(wide)melds.push_back({{a,a,a,a},3,-1}); // open kan
  else if(i==0)melds.push_back({{a,a,a,a},1,3}); // added kan
  else if(i==1)melds.push_back({{-1,a,a,-1},-1,-1}); // closed kan
  else melds.push_back({{a,a,a},0,-1});
 }
 state.drawn=-1;
 auto frame=[&](int ms,bool update){
  auto data=state.encode();
  return clock.frame(s,w,h,update?data.data():nullptr,data.size(),int64_t(ms)*1000000,true);
 };
 assert(!frame(0,true));
 auto original=clock.tracks;
 auto hits=s.result;
 auto stable=[&](int unchanged){
  int checked=0;
  for(const auto &before:original){
   const auto &key=before.key;
   if(key.seat!=seat||(key.zone!=Open&&!(key.zone==Hand&&key.slot<unchanged)))continue;
   auto it=find_if(s.anchors.begin(),s.anchors.end(),[&](const Anchor &k){
    return k.zone==key.zone&&k.seat==seat&&k.slot==key.slot;
   });
   assert(it!=s.anchors.end());
   const Instance &p=s.inst[it-s.anchors.begin()];
   assert(Track::same(before.to,p));
   if(key.zone==Hand&&seat==0)for(int j=12+4*key.slot;j<16+4*key.slot;j++)
    assert(hits[j]==s.result[j]);
   ++checked;
  }
  assert(checked>=unchanged+3*groups);
 };
 state.drawn=seat;
 hand.push_back(seat?-1:60);
 assert(frame(10,true));stable(n);
 assert(frame(90,false));stable(n);
 assert(frame(174,false));stable(n);
 assert(!frame(175,false));stable(n); // Standalone draw remains 165 ms.
 // Check all corners of the full rack, including the upper tile of a kan.
 size_t tileCount=0;
 for(int k=0;k<4;k++){
  tileCount+=state.hand[k].size()+state.river[k].size();
  for(const auto &m:state.melds[k])tileCount+=m.tiles.size();
 }
 assert(s.inst.size()==tileCount);
 checkMelds(s,seat);
 winnerBounds(state,seat,w,h);
 if(seat==0&&!groups){
  const float span=(s.result[12+13*4+2]-s.result[12])/w;
  // Limit the height on ultra-wide surfaces. The near rail crosses
  // behind the hand, leaving the full face clear of the screen edge.
  assert(span>.72f&&span<.83f);
  if(w<2.25f*h)assert(span>.81f);
  assert(s.result[13]>.77f*h&&s.result[13]<.86f*h);
  assert(s.result[15]>.95f*h&&s.result[15]<.96f*h);
 }
 for(size_t i=0;i<s.inst.size();i++){
  auto k=s.anchors[i];
  if(k.seat!=seat||(k.zone!=Hand&&k.zone!=Open))continue;
  auto p=s.inst[i];
  if(k.zone==Hand&&seat){
   assert(p.face==35&&p.pitch==rackPitch(seat)&&p.pitch>1.42f);
   auto back=p.world(0,0,.62f),front=p.world(0,0,0);
   auto foot=p.world(0,.66f,0),crown=p.world(0,-.66f,.62f);
   // The narrow edge stays planted, including on the angled side walls.
   assert((back.x-front.x)*p.x+(back.y-front.y)*p.y<0);
   assert(abs(hypotf(back.x-front.x,back.y-front.y)-.62f*p.scale*sinf(p.pitch))<1e-5f);
   const float tall=1.32f*sinf(p.pitch)+.62f*cosf(p.pitch);
   assert(abs(foot.z)<1e-5f&&abs(crown.z-tall*p.scale)<1e-5f);
   if(seat&1){
    auto hi=projected(s,p,0,-.66f),lo=projected(s,p,0,.66f);
    assert(abs(hi.x-lo.x)>.25f*s.unit*p.scale);
   }
  }else if(k.zone==Hand)frontFace(s,p,k.slot);
  else{
   assert(p.pitch==0);
   // Only perspective should enlarge a near meld relative to the far rack.
   if(seat==0)assert(abs(p.scale-findTile(s,Hand,2,0).scale)<1e-5f);
  }
  for(float u:{-.5f,.5f})for(float v:{-.66f,.66f})for(float z:{0.f,.62f}){
   auto corner=p.world(u,v,z);
   auto q=s.project(corner.x,corner.y,corner.z);
   assert(q.x>0&&q.x<w&&q.y>0&&q.y<h);
   // The top-left indicator tray is drawn by the HUD.
   assert(q.y>.112f*h||q.x>trayRight(w,h));
   if(seat==0&&k.zone==Hand){
    int j=12+4*k.slot;
    if(z>0)assert(q.x>=s.result[j]&&q.x<=s.result[j+2]);
    assert(q.y>=s.result[j+1]&&q.y<=s.result[j+3]+.001f);
   }
  }
 }
 state.drawn=-1;state.last=seat;
 hand.pop_back();state.river[seat].push_back(60);
 assert(frame(200,true));stable(n);
 assert(frame(300,false));stable(n);
 assert(!frame(410,false));stable(n);
 if(seat==0){
  state.drawn=0;hand.push_back(64);
  assert(frame(420,true));
  assert(!frame(600,false));stable(n);
  // Discard the penultimate tile instead. Only the draw should move in.
  state.drawn=-1;state.tsumogiri=0;
  state.river[0].push_back(hand[n-1]);hand.erase(hand.begin()+n-1);
  assert(frame(620,true));stable(n-1);
  assert(frame(710,false));stable(n-1);
  assert(!frame(840,false));stable(n-1);
 }
}

struct Box {
 float left=1e6f,top=1e6f,right=-1e6f,bottom=-1e6f;
 void include(float x,float y){
  left=min(left,x);top=min(top,y);right=max(right,x);bottom=max(bottom,y);
 }
 bool separate(const Box &b) const {
  return right<b.left||left>b.right||top>b.bottom||bottom<b.top;
 }
};

static void checkMelds(const Scene &s,int seat){
 vector<pair<Anchor,Box>> faces;
 for(size_t i=0;i<s.inst.size();i++){
  const auto &key=s.anchors[i];
  if(key.seat!=seat||key.zone!=Open)continue;
  const auto &p=s.inst[i];
  Box cap;
  for(float x:{-.5f,.5f})for(float y:{-.66f,.66f}){
   auto pt=p.world(x,y,.62f);
   float t=Focal*EyeCos/(Focal*EyeCos-pt.z);
   cap.include(pt.x*t,(pt.y+pt.z*EyeSin/EyeCos)*t);
   if(!seat&&!s.info.winner(seat))assert(s.project(pt.x,pt.y,pt.z).x>s.result[s.result.size()-6]);
  }
  for(const auto &other:faces){
   // The upper and lower tile of the same added kan intentionally overlap.
   if(p.z>0&&other.first.called&&other.first.slot/4==key.slot/4)continue;
   assert(cap.separate(other.second));
  }
  faces.emplace_back(key,cap);
 }
}

static void winnerBounds(State state,int seat,int w,int h){
 // WinArt leaves the following lanes clear, including the space above
 // the action rail at y=.896. Test all four corners of every solid.
 // The side spotlights track the racks after the table stops growing.
 const float inset=.5f-min(.36f,12.15f/18.62f*h/w);
 const Box lane[]={{.12f,.742f,.88f,.890f},{1-inset-.05f,.105f,1-inset+.05f,.724f},
                   {.268f,.019f,.732f,.112f},{inset-.05f,.105f,inset+.05f,.724f}};
 state.flags=16|(1<<(7+2*seat));
 for(int &tile:state.hand[seat])if(tile<0)tile=4;
 auto input=state.encode();
 Scene s(nullptr);
 s.update(w,h,input.data(),input.size());
 checkMelds(s,seat);
 for(size_t i=0;i<s.inst.size();i++){
  auto k=s.anchors[i];
  if(k.seat!=seat||k.zone==River)continue;
  const auto &r=lane[seat];
  for(float x:{-.5f,.5f})for(float y:{-.66f,.66f})for(float z:{0.f,.62f}){
   Pt p=projected(s,s.inst[i],x,y,z);
   assert(p.x>=r.left*w&&p.x<=r.right*w&&p.y>=r.top*h&&p.y<=r.bottom*h);
  }
 }
}

static void balancedWalls(int w,int h){
 State state;
 state.drawn=-1;
 for(int k=1;k<4;k++)state.hand[k].assign(13,-1);
 auto input=state.encode();
 Scene s(nullptr);
 s.update(w,h,input.data(),input.size());
 for(int slot=0;slot<13;slot++){
  auto east=findTile(s,Hand,1,slot),west=findTile(s,Hand,3,12-slot);
  for(float end:{-.66f,.66f}){
   Pt a=projected(s,east,0,end),b=projected(s,west,0,end);
   assert(abs(a.x+b.x-w)<.005f&&abs(a.y-b.y)<.005f);
  }
 }
 for(int k=1;k<4;k++){
  Motion clock;
  clock.frame(s,w,h,input.data(),input.size(),0,true);
  State drawn=state;
  drawn.drawn=k;drawn.hand[k].push_back(-1);
  auto next=drawn.encode();
  for(int ms:{0,40,80,120,165}){
   clock.frame(s,w,h,ms?nullptr:next.data(),next.size(),int64_t(ms+1)*1000000,true);
   const auto p=findTile(s,Hand,k,13);
   for(float x:{-.5f,.5f})for(float y:{-.66f,.66f})for(float z:{0.f,.62f}){
    auto q=projected(s,p,x,y,z);
    assert(q.y>.112f*h||q.x>trayRight(w,h));
    if(k==1)assert(q.y>.116f*h);
   }
  }
 }
}

// Follow an actual hand -> river -> next draw transition. Test the final
// column both against the dial and against the crowded third row.
static void discardRoute(int w,int h,int seat,bool drawn,bool reach,bool fast,bool crowded=false){
 State state;
 const int next=(seat+1)%4,slot=drawn?13:5,last=crowded?21:reach?17:5;
 state.flags=0;state.fast=fast;state.drawn=seat;state.last=(seat+3)%4;
 for(int k=0;k<4;k++){
  state.river[k].clear();
  state.hand[k].clear();
  for(int i=0;i<13+(seat==k);i++)state.hand[k].push_back(k?-1:4*i);
 }
 state.river[seat].assign(last,80);
 if(crowded&&!reach)state.sideways[seat]=14;
 state.river[state.last].push_back(84);
 Scene s(nullptr);
 Motion clock;
 auto before=state.encode();
 assert(!clock.frame(s,w,h,before.data(),before.size(),0,true));
 const Instance start=findTile(s,Hand,seat,slot);
 state.hand[seat].erase(state.hand[seat].begin()+slot);
 state.river[seat].push_back(4*slot);state.last=seat;
 if(reach)state.sideways[seat]=last;
 state.tsumogiri=drawn;state.drawn=next;state.hand[next].push_back(next?-1:76);
 auto after=state.encode();
 Scene dest(nullptr);
 dest.update(w,h,after.data(),after.size());
 const auto end=findTile(dest,River,seat,last),rack=findTile(dest,Hand,next,13);
 auto frame=[&](int ms,bool update=false){
  const int64_t time=1000000+int64_t(ms)*(fast?460000:1000000);
  return clock.frame(s,w,h,update?after.data():nullptr,after.size(),time,true);
 };
 float previous=0,descent=0;
 for(int ms=0;ms<=345;ms++){
  assert(frame(ms,ms==0)==(ms<345));
  const Instance tile=findTile(s,River,seat,last),draw=findTile(s,Hand,next,13);
  if(ms==32){
   const float dx=(tile.x-start.x)*start.ca+(tile.y-start.y)*start.sa;
   const float dy=(tile.y-start.y)*start.ca-(tile.x-start.x)*start.sa;
   assert(dy>0);
   if(drawn)assert(abs(dx)>.003f);
   else assert(abs(dx)<.001f);
  }
  const float turn=tile.sa*start.ca-tile.ca*start.sa;
  if(ms<=52||!reach)assert(abs(turn)<.001f);
  if(reach&&ms==101)assert(turn>.4f&&turn<.8f);
  if(ms==120){
   assert(frame(ms,true)); // HUD-only refresh mid-discard
   assert(Track::same(tile,findTile(s,River,seat,last)));
  }
  if(ms<202){
   assert(tile.marker==0&&draw.scale<.01f);
   if(ms>=167){
    assert(abs(tile.x-end.x)<.001f);
    if(crowded&&seat==2)assert(tile.y<=end.y+.001f&&end.y-tile.y<=tile.z+.001f);
    else assert(abs(tile.y-end.y)<.001f);
    assert(abs(tile.pitch)<.001f&&abs(tile.rollSin)<.001f);
    assert(abs(tile.ca-end.ca)<.001f&&abs(tile.sa-end.sa)<.001f);
    if(ms==167)assert(tile.z>.62f*Scene::riverSize);
    if(ms>167){
     assert(previous-tile.z>descent&&tile.z>0);
     descent=previous-tile.z;
    }
    previous=tile.z;
   }
  }else{
   assert(Track::same(tile,end)&&tile.marker==1&&tile.z==0);
   assert(draw.scale>.5f);
   if(ms<345)assert(draw.z>rack.z);
   else assert(Track::same(draw,rack));
  }
  for(size_t i=0;i<s.inst.size();i++)
   if(s.anchors[i].zone==Hand&&s.anchors[i].seat)assert(s.inst[i].face==35);
  const auto &moving=ms<202?tile:draw;
  const int actor=ms<202?seat:next;
  for(float x:{-.5f,.5f})for(float y:{-.66f,.66f})for(float z:{0.f,.62f}){
   const auto q=projected(s,moving,x,y,z);
   assert(q.x>0&&q.x<w&&q.y>0&&q.y<h);
   assert(q.y>.112f*h||q.x>trayRight(w,h));
   if(actor==1&&q.x>.982f*w-2*min(.115f*h,.074f*w))assert(q.y>.116f*h);
  }
 }
 assert(!frame(370)); // No idle continuation after the contact.
}

static void quietInsert(int w,int h){
 State state;
 state.flags=0;state.hand[0].clear();
 for(int i=1;i<=13;i++)state.hand[0].push_back(4*i);
 state.hand[0].push_back(0); // Cross the entire rack to insert on the left.
 Scene s(nullptr);
 Motion clock;
 auto frame=[&](int ms,bool update=false){
  const auto input=state.encode();
  return clock.frame(s,w,h,update?input.data():nullptr,input.size(),int64_t(ms)*1000000,true);
 };
 assert(!frame(0,true));
 const Instance first=findTile(s,Hand,0,0);
 const auto origin=first.world(0,0,.31f);
 state.drawn=-1;state.last=0;state.tsumogiri=0;
 state.river[0].push_back(52);
 for(int i=0;i<13;i++)state.hand[0][i]=4*i;
 state.hand[0].pop_back();
 assert(frame(10,true));
 float x=findTile(s,Hand,0,0).x;
 for(int ms=10+118;ms<=10+318;ms+=2){
  assert(frame(ms)==(ms<328));
  auto tile=findTile(s,Hand,0,0);
  assert(tile.face==face(0)&&tile.x<=x+.001f);
  x=tile.x;
  auto up=[&](World p){return (EyeCos*(p.y-origin.y)+EyeSin*(p.z-origin.z))/first.scale;};
  assert(abs(up(tile.world(0,0,.31f)))<.17f);
  if(ms>=158&&ms<=298){
   // All eight corners must clear the front plane of the stationary
   // neighbour. Screen overlap is deliberate, solid overlap is not.
   for(float a:{-.5f,.5f})for(float b:{-.66f,.66f})for(float c:{0.f,.62f}){
    const auto p=tile.world(a,b,c);
    const float depth=EyeCos*(p.z-origin.z)-EyeSin*(p.y-origin.y);
    assert(depth>.34f*first.scale);
   }
  }
 }
 const auto inserted=findTile(s,Hand,0,0);
 assert(inserted.x==first.x&&inserted.y==first.y&&inserted.z==first.z);
}

static void draggedRelease(){
 State state;
 state.selected=1;state.drag=1000;state.flags=0;
 Motion clock;
 Scene s(nullptr);
 auto frame=[&](int ms,bool update,bool enabled=true){
  auto v=state.encode();
  return clock.frame(s,1280,800,update?v.data():nullptr,v.size(),int64_t(ms)*1000000,enabled);
 };
 assert(!frame(0,true));
 const auto finger=findTile(s,Hand,0,1);
 state.hand[0]={8,53};state.river[0]={53};
 state.last=0;state.drawn=-1;state.tsumogiri=0;state.selected=-1;state.drag=0;
 assert(frame(10,true)&&Track::same(finger,findTile(s,River,0,0)));
 assert(frame(40,false));
 auto moving=findTile(s,River,0,0);
 assert(moving.z<finger.z&&moving.y>finger.y); // no second lift or pause
 assert(frame(211,false)&&findTile(s,River,0,0).marker==0);
 assert(frame(212,false)&&findTile(s,River,0,0).marker==1);
 assert(!frame(213,false,false)); // Stop an in-progress reinsert as well.
 assert(!frame(214,false));
}

static void replacementDraw(){
 State state;
 Motion clock;
 Scene s(nullptr);
 state.flags=0;state.drawn=2;state.hand[2].assign(14,-1);
 auto frame=[&](int ms,bool update=false){
  auto input=state.encode();
  return clock.frame(s,1280,800,update?input.data():nullptr,input.size(),int64_t(ms)*1000000,true);
 };
 assert(!frame(0,true));
 state.hand[2].resize(11);
 state.melds[2].push_back({{-1,4,4,-1},-1,-1});
 assert(frame(10,true));
 assert(frame(269)&&findTile(s,Hand,2,10).scale<.01f);
 assert(frame(270)&&findTile(s,Hand,2,10).scale>.5f);
 assert(frame(434)&&findTile(s,Hand,2,10).z>0);
 assert(!frame(435));
 const auto draw=findTile(s,Hand,2,10);
 assert(draw.z==0&&draw.face==35&&draw.pitch==rackPitch(2));
}

static void longRivers(int w,int h,int declaration){
 State state;
 state.drawn=-1;
 for(int k=0;k<4;k++){
  state.hand[k].assign(10,k?-1:20);
  state.melds[k].push_back({{8,8,8,8},1,3});
 }
 Scene s(nullptr);
 array<array<Instance,20>,4> fixed{};
 vector<float> layout;
 for(int count=0;count<=36;count++){
  state.last=count%4;
  for(int k=0;k<4;k++){
   state.river[k].resize(count,8);
   state.sideways[k]=count>declaration?declaration:-1;
  }
  auto input=state.encode();
  s.update(w,h,input.data(),input.size());
  // Scoreboard, seats and self hit targets are independent of all rivers.
  vector<float> base(s.result.begin(),s.result.end()-4);
  if(!count)layout=base;
  assert(base==layout);
  const float label=min(w/1600.f,h/800.f);
  Box dial{layout[0]-layout[2]*.5f,layout[1]-layout[3]*.5f,
           layout[0]+layout[2]*.5f,layout[1]+layout[3]*.5f};
  Box dora{0,0,trayRight(w,h),.112f*h};
  vector<Box> racks,faces,bodies;
  for(size_t i=0;i<s.inst.size();i++){
   const auto &key=s.anchors[i];
   const auto &p=s.inst[i];
   Box screen,face;
   for(float u:{-.5f,.5f})for(float v:{-.66f,.66f})for(float z:{0.f,.62f}){
    auto pt=p.world(u,v,z);
    auto q=s.project(pt.x,pt.y,pt.z);
    screen.include(q.x,q.y);
    if(z>0&&key.zone==River){
     // Intersect the camera ray with z=0. Horizontal top faces become
     // axis-aligned again in this plane, even across differing heights.
     float t=Focal*EyeCos/(Focal*EyeCos-pt.z);
     face.include(pt.x*t,(pt.y+pt.z*EyeSin/EyeCos)*t);
    }
   }
   if(key.zone!=River){racks.push_back(screen);continue;}
   if(key.slot<20){
    if(key.slot==count-1)fixed[key.seat][key.slot]=p;
    assert(Track::samePose(fixed[key.seat][key.slot],p));
    assert(p.scale==Scene::riverSize);
   }
   assert(p.scale>.39f);
   assert(screen.separate(dial)&&screen.separate(dora));
   for(int k:{0,2}){
    float x=layout[4+k*2],y=layout[5+k*2];
    assert(screen.separate({x-104*label,y-58*label,x+104*label,y+58*label}));
   }
   for(auto &other:faces)assert(face.separate(other));
   faces.push_back(face);bodies.push_back(screen);
  }
  assert(int(faces.size())==4*count);
  for(auto &body:bodies)for(auto &rack:racks)assert(body.separate(rack));
 }
}

static void settlement(int w,int h,int other){
 Scene s(nullptr);
 Motion clock;
 State state;
 const int first=1<<7,second=2<<(7+2*other);
 state.flags=first|second; // Ignored without the settlement flag.
 state.fast=1;state.drawn=-1;
 for(int k=0;k<4;k++){
  // Even if a malformed live frame passes real IDs, the three concealed
  // hands must stay hidden. Put the open kan against a crowded corner.
  state.hand[k].assign(10,20);
  state.melds[k].push_back({{52,53,53,53},1,3});
  state.river[k].assign(36,8);
  state.sideways[k]=17;
 }
 auto frame=[&](int ms,bool update,bool enabled=true){
  auto input=state.encode();
  return clock.frame(s,w,h,update?input.data():nullptr,input.size(),int64_t(ms)*1000000,enabled);
 };
 auto hand=[&](int seat,int slot=0){return findTile(s,Hand,seat,slot);};
 assert(!frame(0,true));
 const Instance own=hand(0);
 assert(s.showMeter&&s.camera.meterSize==Scene::meterScale&&own.pitch==HandPitch);
 const auto crown=projected(s,hand(other),0,-.66f);
 for(int k=1;k<4;k++){
  assert(hand(k).pitch==rackPitch(k)&&hand(k).face==35);
  assert(hand(k).scale==hand(1).scale);
 }
 state.hand[0].push_back(88);state.hand[other].push_back(88);
 state.flags|=16;
 assert(frame(20,true));
 assert(!s.showMeter&&s.camera.meterSize==0&&Track::same(own,hand(0)));
 auto match=projected(s,hand(other),0,.66f,0);
 assert(abs(crown.x-match.x)<.001f&&abs(crown.y-match.y)<.001f);
 assert(frame(210,false)); // At the first reveal cue, still upright.
 assert(Track::same(own,hand(0))&&hand(other).pitch==rackPitch(other)-Pi);
 assert(frame(270,false));
 assert(hand(0).pitch<HandPitch&&hand(other).pitch==rackPitch(other)-Pi);
 assert(frame(470,false));
 assert(hand(0).z>0&&hand(0).z<own.z);
 assert(hand(other).pitch<0&&hand(other).pitch>-Pi*.5f);
 for(int k=1;k<4;k++)if(k!=other)assert(hand(k).pitch==rackPitch(k)&&hand(k).face==35);
 const auto moving=hand(other);
 assert(frame(470,true)); // An unchanged HUD update must not restart a flip.
 assert(Track::same(moving,hand(other)));
 assert(frame(710,false));
 assert(hand(0).pitch==0&&hand(0).z==0&&hand(other,10).pitch<0);
 assert(!frame(795,false)); // Fast play leaves the 85 ms stagger intact.
 for(int k:{0,other}){
  assert(hand(k).pitch==0&&hand(k).z==0);
  assert(hand(k,10).face==face(88)&&hand(k,10).marker==1);
  checkMelds(s,k);
 }
 // A replay recreates the standing pose after the original tracks end.
 state.flags^=1<<15;
 assert(frame(900,true)&&Track::same(own,hand(0)));
 assert(frame(1350,false)&&hand(0).z>0);
 state.flags|=1<<16;
 assert(!frame(1360,true)&&hand(0).z==0&&hand(other).pitch==0);
 state.flags=16|first|second;
 assert(!frame(1500,true,false)&&hand(0).z==0&&hand(other).pitch==0);
 state.flags=16; // A cut away from a win must also be safe with motion on.
 assert(!frame(1600,true)&&hand(0).pitch==HandPitch);
 for(int k=1;k<4;k++)assert(hand(k).pitch==rackPitch(k)&&hand(k).face==35);
}

static void acceptedBet(int seat){
 State state;
 Motion clock;
 Scene s(nullptr);
 auto frame=[&](int ms,bool update=true,bool enabled=true){
  auto input=state.encode();
  return clock.frame(s,1280,800,update?input.data():nullptr,input.size(),int64_t(ms)*1000000,enabled);
 };
 const int bit=1<<seat;
 state.flags=bit;
 assert(!frame(0)); // Restoring an already paid stick is silent and still.
 int original=s.camera.seat[seat];
 assert((original&8)&&original<256);
 state.flags=0;
 assert(!frame(1)&&s.camera.seat[seat]==(original&~8));
 state.flags=bit;
 int prior=256;
 auto hit=s.result;
 for(int t=0;t<=74;t++){
  // Renderer may get another snapshot during the glide.
  assert(frame(t+2,t%9==0)==(t<74));
  assert((s.camera.seat[seat]&255)==original&&s.result==hit);
  const int now=s.camera.seat[seat]>>8;
  assert(now<prior&&now>=0);
  for(int k=0;k<4;k++)if(k!=seat)assert(s.camera.seat[k]<256);
  prior=now;
 }
 assert(prior==0&&!frame(81));
 state.flags=0;
 assert(!frame(90));
 state.flags=bit;
 assert(frame(100));
 assert(!frame(111,false,false)&&s.camera.seat[seat]==original);
 assert(!frame(120,false)); // No phantom glide after a menu/seek.
 state.flags=0;
 assert(!frame(140));
 state.fast=1;
 state.flags=bit;
 assert(!frame(151)&&s.camera.seat[seat]==original);
}

static void squareTable(int w,int h){
 State state;
 state.hand[0].assign(14,8);
 state.river[0].assign(18,8);
 Scene s(nullptr);
 const auto input=state.encode();
 s.update(w,h,input.data(),input.size());
 const float felt=s.camera.lens[3],rail=felt+Scene::railWidth;
 // Even the widest visible part of the near rail leaves room on both
 // sides. On a phone, the two end rails can lie beyond the viewport.
 const float bottom=(s.cy-h)/s.unit;
 const float nearY=max(-rail,bottom/(EyeCos-EyeSin*bottom/Focal));
 assert(s.project(-rail,nearY,0).x>.03f*w);
 assert(s.project(rail,nearY,0).x<.97f*w);
 if(w>=2*h){
  assert(s.project(0,felt,0).y<0&&s.project(0,-felt,0).y>h);
  assert(s.project(-rail,nearY,0).x>.04f*w);
 }
 assert(s.sideRadius<felt&&s.sideRadius>Scene::outer);
 assert(s.result[7]<.734f*h);
 // Do not trade a larger river for a larger or shifted hand.
 const float width=s.result[14]-s.result[12];
 const float previous=min(2.84f*h/22.f,.82f*w/(14*1.018f+.29f));
 assert(abs(width-previous)<.01f);
 assert(abs(s.result[15]-h*(.5f+10.05f/22.f))<.01f);
}
int main(){
 for(auto size:{Pt{1024,768},Pt{1280,800},Pt{1920,1080},Pt{2160,1080},Pt{2712,1220},Pt{2040,800}})
  squareTable(int(size.x),int(size.y));
 for(int k=0;k<4;k++)acceptedBet(k);
 for(auto size:{Pt{1024,768},Pt{1440,960},Pt{1280,720},Pt{2712,1220},Pt{1920,800},Pt{2040,800}})
  for(int declaration:{-1,0,5,11,12,15,17,18,19,21,22,24,30,35})
   longRivers(int(size.x),int(size.y),declaration);
 for(auto size:{Pt{1024,768},Pt{1280,800},Pt{1280,720},Pt{2712,1220},Pt{2040,800}}){
  balancedWalls(int(size.x),int(size.y));
  quietInsert(int(size.x),int(size.y));
  for(int seat=0;seat<4;seat++)for(bool drawn:{false,true})for(bool reach:{false,true})
   for(bool fast:{false,true})discardRoute(int(size.x),int(size.y),seat,drawn,reach,fast);
  for(int seat:{1,2})for(bool drawn:{false,true})for(bool reach:{false,true})
   discardRoute(int(size.x),int(size.y),seat,drawn,reach,false,true);
  for(int other=1;other<=3;other++)settlement(int(size.x),int(size.y),other);
  for(int seat=0;seat<4;seat++)for(int groups=0;groups<=4;groups++)
   for(bool wide:{false,true})stableRack(int(size.x),int(size.y),seat,groups,wide);
 }
 draggedRelease();
 replacementDraw();
 State state;
 Motion clock;
 Scene s(nullptr);
 int w=1600;
 auto frame=[&](int ms,bool update=true,bool enable=true){
  auto data=state.encode();
  bool next=clock.frame(s,w,800,update?data.data():nullptr,data.size(),int64_t(ms)*1000000,enable);
  assert(s.inst.size()==s.anchors.size());
  for(auto &p:s.inst){
   assert(isfinite(p.x+p.y+p.z+p.scale)&&p.scale>0);
   assert(abs(p.rollCos*p.rollCos+p.rollSin*p.rollSin-1)<1e-4f);
  }
  return next;
 };
 auto tile=[&](Zone z,int seat,int slot){return findTile(s,z,seat,slot);};
 assert(!frame(0));
 auto oldBounds=s.result;
 auto level=tile(Hand,0,1);
 state.selected=1;
 assert(frame(1));
 assert(s.result[19]>=oldBounds[19]);
 auto hits=s.result;
 assert(frame(51,false));
 assert(tile(Hand,0,1).z>level.z&&tile(Hand,0,1).z<level.z+EyeSin*Scene::raise*level.scale);
 assert(!frame(111,false));
 auto raised=tile(Hand,0,1);
 assert(raised.pitch==HandPitch&&abs(raised.z-level.z-EyeSin*Scene::raise*level.scale)<.001f);
 assert(tile(River,1,0).marker==4); // red five matches ordinary five
 state.drag=90;
 assert(!frame(121));
 assert(hits==s.result);
 auto dragged=tile(Hand,0,1);
 assert(dragged.z>raised.z&&dragged.pitch==HandPitch);
 auto still=projected(s,level,0,0),finger=projected(s,dragged,0,0);
 assert(abs(finger.x-still.x)<.001f&&abs(still.y-finger.y-90)<.001f);
 state.selected=-1;state.drag=0;state.drawn=1;state.last=0;
 state.hand[0]={8,53};state.hand[1].push_back(-1);state.river[0]={53};
 assert(frame(140));
 assert(Track::same(tile(River,0,0),dragged));
 assert(frame(240,false));
 assert(tile(River,0,0).z>1);
 assert(tile(River,0,0).pitch>HandPitch&&tile(River,0,0).pitch<0);
 assert(tile(Hand,1,1).scale<.01f);
 assert(frame(341,false));
 assert(tile(River,0,0).marker==0); // Still airborne at 201 ms.
 assert(frame(342,false));
 assert(tile(River,0,0).marker==1);
 assert(frame(350,false));
 assert(tile(River,0,0).z==0);
 assert(tile(Hand,1,1).scale>.5f);
 assert(frame(440,false));
 assert(!frame(486,false)); // 202 ms to contact and 143 ms to settle
 state.drawn=2;state.last=1;state.fast=1;
 state.hand[1].pop_back();state.river[1].push_back(8);state.hand[2].push_back(-1);
 assert(frame(500));
 assert(tile(River,1,1).rollCos<-.99f);
 assert(tile(River,1,1).pitch==rackPitch(1));
 assert(frame(545,false));
 auto mid=tile(River,1,1);
 assert(abs(mid.rollSin)>.9f);
 assert(mid.pitch>0&&mid.pitch<Pi*.5f);
 // Matching the incoming tile must neither restart the reveal nor light it early.
 state.selected=0;
 assert(frame(545));
 assert(tile(River,1,1).z==mid.z);
 assert(frame(592,false));
 assert(tile(River,1,1).marker==0);
 assert(frame(593,false));
 assert(tile(River,1,1).marker==4); // Fast contact at 92.92 ms.
 assert(frame(640,false));
 assert(!frame(660,false));
 assert(tile(River,1,1).rollCos==1);
 assert(tile(River,1,1).pitch==0);
 state.selected=1;
 assert(frame(670));
 assert(!frame(675,false,false));
 assert(tile(Hand,0,1).z==raised.z);
 w=1280;state.selected=-1;
 assert(!frame(680));
 assert(tile(Hand,0,1).z>1&&tile(Hand,0,1).pitch==HandPitch);
 for(int i=0;i<1000;i++){
  state.selected=i%2;
  frame(690+i*8);
 }
 assert(!frame(9100,false));
 // A pon removes the old ring immediately, including the first lifted frame.
 state.selected=-1;state.last=3;state.drawn=-1;
 state.river[1].pop_back();state.hand[2].clear();
 state.melds[2].push_back({{8,8,8},0,-1});
 assert(frame(9200));
 assert(tile(Open,2,0).marker==0);
 assert(frame(9220,false));
 assert(tile(Open,2,0).z>0&&tile(Open,2,0).marker==0);
 assert(!frame(9400,false));
 puts("motion checks passed");
}
