#pragma once
#include "scene.hpp"

namespace table {

// One live track per destination. Retargeting always samples the previous
// curve at the new frame time, never the previous curve's eventual endpoint.
struct Track {
 Anchor key;
 Instance from,to;
 int64_t start=0;
 float ms=0,lift=0,tilt=0,pull=0;
 bool entering=false,unrack=false,reinsert=false,claimed=false,releasing=false,settling=false,fromDraw=false;

 static float ease(float t){
  t=clamp(t,0.f,1.f);
  return t*t*(3-2*t);
 }
 static float mix(float a,float b,float t){return a+(b-a)*t;}
 // Short acceleration and braking ramps leave a steady carry in between.
 // In particular a long insert should not shoot across the central slots.
 static float carry(float t){
  t=clamp(t,0.f,1.f);
  constexpr float ramp=.20f;
  if(t<ramp)return t*t/(2*ramp*(1-ramp));
  if(t>1-ramp)return 1-(1-t)*(1-t)/(2*ramp*(1-ramp));
  return (t-.5f*ramp)/(1-ramp);
 }
 static bool samePose(const Instance &a,const Instance &b){
  return a.x==b.x&&a.y==b.y&&a.ca==b.ca&&a.sa==b.sa&&a.scale==b.scale&&
         a.z==b.z&&a.face==b.face&&a.pitch==b.pitch&&
         a.rollSin==b.rollSin&&a.rollCos==b.rollCos;
 }
 static bool same(const Instance &a,const Instance &b){
  return samePose(a,b)&&a.marker==b.marker&&a.accent==b.accent;
 }
 Instance layDown(float t) const {
  Instance p=to;
  // The near rack approaches the felt as a unit. A common lateral curve
  // keeps neighbours flush while the larger foreground tiles recede.
  const float u=ease((t-.06f)/.92f);
  p.x=mix(from.x,to.x,u);p.y=mix(from.y,to.y,u);
  p.z=mix(from.z,to.z,u);p.scale=mix(from.scale,to.scale,u);
  if(key.zone==Hand){
   const float flip=ease((t-.006f*key.slot)/.92f);
   if(key.seat==0){
    // Tip the crowns away, then let the weight carry the tiles down.
    p.pitch=mix(from.pitch,-.91f,ease(t/.33f))*(1-ease((t-.33f)/.64f));
    p.z+=.24f*from.scale*4*u*(1-u);
   }else{
    // The back already faces the centre. Pivot on the bottom bevel as
    // the foot slides slightly outwards, keeping the far edge clear of
    // the third discard row. The support distance in world() keeps z=0.
    p.pitch=mix(from.pitch,0,flip);
    auto heel=[](float pitch){return .66f*cosf(pitch)+.31f*(1+sinf(pitch));};
    float inward=(heel(p.pitch)-mix(heel(from.pitch),.62f,u))*p.scale;
    p.x=from.x-from.sa*inward;p.y=from.y+from.ca*inward;
   }
   if(to.marker)p.accent=ease((t-.80f)/.20f);
  }
  return p;
 }
 Instance sample(int64_t now,bool &active) const {
  if(ms<=0)return to;
  const float t=float(now-start)*1e-6f/ms;
  if(t>=1)return to;
  active=true;
  if(t<=0)return from;
  if(settling)return layDown(t);
  const bool discard=key.zone==River&&(releasing||unrack);
  const bool sideways=discard&&abs(from.ca*to.sa-from.sa*to.ca)>.9f;
  // The separated draw has a clear approach. A hand discard has to come
  // out of its slot first. Both align over the river before contact.
  const float take=releasing&&lift==0?0:fromDraw?.13f:.185f;
  const float u=discard?carry((t-take)/(.825f-take)):
                reinsert?carry((t-.15f)/.70f):entering?ease(t/.91f):
                releasing?ease((t-.145f)/.745f):unrack?ease((t-.215f)/.67f):
                lift>0?ease((t-.09f)/.82f):ease(t);
  const float arc=4*t*(1-t);
  Instance p=to;
  p.x=mix(from.x,to.x,u);p.y=mix(from.y,to.y,u);
  float rise=lift*arc;
  if(discard){
   // Withdraw in this seat's frame. Far draws slide off their narrow
   // edge before rising, clear of the score trays in the upper corners.
   const float reach=unrack?ease(t/.145f):ease(t/(fromDraw?.175f:.21f));
   const float away=pull*reach*(1-u);
   p.x-=from.sa*away;p.y+=from.ca*away;
   const float up=unrack?ease((t-(fromDraw?.15f:.065f))/.23f):reach;
   // Release the last tile-width under gravity. At .825 the tile still
   // clears its neighbours. The base meets the felt with finite speed
   // and arrests there without a second bounce or an extra input frame.
   const float fall=max(0.f,2*t-1);
   rise=up*mix(lift,sideways?1.37f:1.16f,u)*(1-fall*fall);
   if(unrack&&(key.seat==1||key.seat==2)){
    // Beyond the sixth column the two upper corners tuck under the HUD.
    // Carry those rare discards inside the trays, then finish the far
    // drop from the open felt in front of the third row.
    const float column=to.x*from.ca+to.y*from.sa;
    const float guard=clamp(column-2.65f,0.f,1.8f)*ease((.825f-t)/.205f);
    const float bow=guard*(fromDraw?ease((t-.12f)/.25f):u);
    p.x-=from.ca*bow;p.y-=from.sa*bow;
    if(key.seat==2&&to.y>6.5f)p.y-=(rise+.28f*guard)*clamp(column-3.95f,0.f,1.f);
   }
  }else if(releasing){
   // The player's own tiles moving to an open set.
   rise=lift*ease(t/.24f)*ease((1-t)/.76f);
   p.y+=.28f*rise;
  }else if(reinsert){
   // Pull towards the eye, not up across the river. The camera-normal
   // clearance is over .70 of a width for a .62-thick tile, while the
   // apparent rise along the face is only .13 of a width.
   rise=lift*ease(t/.15f)*ease((1-t)/.15f);
   p.y-=(EyeSin-.18f)/EyeCos*rise;
  }else if(claimed){
   // Carry the taken discard above its partners, then approach the
   // sideways slot from the felt so the far rack stays in the viewport.
   p.x+=to.ca*rise*.72f;
   p.y+=to.sa*rise*.72f;
  }else if(unrack){
   // Pull forward in the *source* seat's frame before moving sideways.
   // Even a call returning to the same rack must clear its upright neighbours.
   // Keep the far rack below the screen edge as the solid rises.
   const float away=.90f*lift*arc;
   p.x-=from.sa*away;p.y+=from.ca*away;
   if(key.zone==Open){
    // Allow for the wider diagonal while adjacent tiles turn together.
    // The pitch pivot and shadow both travel with this temporary spacing.
    const float spread=(key.slot%4-1.5f)*.21f*from.scale*
                       ease((t-.16f)/.12f)*ease((.83f-t)/.12f);
    p.x+=from.ca*spread;p.y+=from.sa*spread;
   }
  }
  p.scale=mix(from.scale,to.scale,u);
  p.z=mix(from.z,to.z,entering?t*t:releasing?u:ease(t))+rise;
  if(from.ca!=to.ca||from.sa!=to.sa){
   // A declaration turns only after extraction. Show the sideways face
   // square to its slot for the whole final drop.
   float yaw=sideways?ease((t-.29f)/.51f):u;
   float angle=atan2f(from.ca*to.sa-from.sa*to.ca,from.ca*to.ca+from.sa*to.sa)*yaw;
   float c=cosf(angle),s=sinf(angle);
   p.ca=from.ca*c-from.sa*s;p.sa=from.ca*s+from.sa*c;
  }
  // Decrease pitch only after extraction. Keep the bottom cap facing
  // the table centre until the actual reveal begins, then land face up.
  const float turn=unrack?ease((t-.195f)/.59f):u;
  p.pitch=mix(from.pitch,to.pitch,unrack?ease((t-.15f)/.63f):u);
  const bool hide=to.face==35&&from.face!=35;
  if(from.rollSin||from.rollCos!=1||tilt||hide){
   float bank=discard||reinsert?ease((t-.21f)/.22f)*ease((.81f-t)/.25f):arc;
   float roll=atan2f(from.rollSin,from.rollCos)*(1-turn)+tilt*bank;
   // Turn the outer two tiles of our own closed kan down using their
   // real faces. The back cap meets the static amber tile at contact.
   if(hide){p.face=from.face;roll+=Pi*turn;}
   p.rollSin=sinf(roll);p.rollCos=cosf(roll);
  }
  // Let a hand selection fade, but keep the river and meld accents on
  // the table. The first sample at contact returns the marked destination.
  if(from.marker!=to.marker){
   if(from.marker&&t<.45f){
    p.marker=from.marker;p.accent=from.accent*(1-ease(t/.45f));
   }else if(claimed||discard)p.marker=0;
   else if(to.marker)p.accent=ease(t);
  }else p.accent=mix(from.accent,to.accent,ease(t));
  return p;
 }
};

struct Motion {
 vector<Track> tracks,next;
 int width=0,height=0;
 int winners=0;
 bool replay=false;
 int64_t previous=0;
 // A stick belongs to the accepted bet, not to the declaration tile.
 // Bits 8..15 of each seat carry its remaining glide only while in flight.
 int placed=0;
 bool meterWasVisible=false;
 int64_t stickAt[4]{};
 bool sticks(Scene &s,int64_t now,bool continuous){
  int present=0;
  if(s.showMeter)for(int k=0;k<4;k++)if(s.camera.seat[k]&8)present|=1<<k;
  bool active=false;
  for(int k=0;k<4;k++){
   const int bit=1<<k;
   s.camera.seat[k]&=255;
   if(!continuous||!meterWasVisible||!(present&bit)||s.info.fast)stickAt[k]=0;
   else if(!(placed&bit))stickAt[k]=now+74000000;
   if(stickAt[k]>now){
    const float rest=float(stickAt[k]-now)/74000000.f;
    s.camera.seat[k]|=clamp(int(255.f*rest+.5f),1,255)<<8;
    active=true;
   }else stickAt[k]=0;
  }
  placed=present;
  meterWasVisible=s.showMeter;
  return active;
 }
 Motion(){tracks.reserve(MAX_TILES);next.reserve(MAX_TILES);}

 // Match fixed locations first. Match the discarded copy before the hand,
 // since identical non-red tiles carry no physical copy id in MJAI.
 void retarget(const Scene &s,int64_t now,bool animate){
  const int old=int(tracks.size()),count=int(s.inst.size());
  const bool newWin=s.info.winners!=winners||s.info.replay!=replay;
  // A seek away from a result must hide all published faces immediately,
  // even if the producer did not cut its animation epoch on the way back.
  if(winners&&s.info.winners!=winners)animate=false;
  winners=s.info.winners;replay=s.info.replay;
  if(winners&&s.info.finish)animate=false;
  array<int,MAX_TILES> source;
  source.fill(-1);
  array<bool,MAX_TILES> taken{};
  auto bind=[&](int i,int j){if(j>=0){taken[j]=true;source[i]=j;}};
  int additions=0,removals=0,opened=0;
  if(animate){
   for(int i=0;i<count;i++){
    auto key=s.anchors[i];
    if(key.zone==Hand)continue;
    for(int j=0;j<old;j++){
     auto &tr=tracks[j];
     if(taken[j]||tr.key.zone!=key.zone||tr.key.seat!=key.seat||tr.key.slot!=key.slot)continue;
     if(tr.to.face==s.inst[i].face)bind(i,j);
     break;
    }
    if(key.zone==River&&source[i]<0)++additions;
    if(key.zone==Open&&source[i]<0)++opened;
   }
   for(int j=0;j<old;j++)if(!taken[j]&&tracks[j].key.zone==River)++removals;
   // Also guard against a discontinuous history if a producer skips frames.
   if(additions>1||removals>1)animate=false;
  }
  auto hand=[&](int i,bool discard){
   const Anchor &key=s.anchors[i];
   int best=-1,score=-10000;
   for(int j=0;j<old;j++){
    auto &tr=tracks[j];
    if(taken[j]||tr.key.zone!=Hand||tr.key.seat!=key.seat)continue;
    if(key.seat==0&&tr.to.face!=s.inst[i].face&&s.inst[i].face!=35)continue;
    int rank=-abs(tr.key.slot-key.slot);
    if(discard){
     // A hidden tedashi comes from the body of the rack. No private
     // information about an opponent's hand is requested or reconstructed.
     rank=-abs(tr.key.slot-5);
     if(tr.key.draw)rank+=s.info.tsumogiri?50:-30;
     if(tr.to.marker==2)rank+=100;
    }else if(key.zone==Hand||key.seat!=0){
     // Consume equal copies in rack order. Nearest-slot matching can
     // cross two identical tiles when a draw is inserted to their left.
     rank=(tr.key.draw==key.draw?20:0)-tr.key.slot;
    }
    if(rank>score){score=rank;best=j;}
   }
   bind(i,best);
  };
  if(animate){
   for(int i=0;i<count;i++)if(source[i]<0){
    const auto &key=s.anchors[i];
    if(key.zone==River)hand(i,true);
    if(key.zone==Open&&key.called){
     for(int j=0;j<old;j++)
      if(!taken[j]&&tracks[j].key.zone==River&&tracks[j].to.face==s.inst[i].face){
       bind(i,j);break;
      }
    }
   }
   for(int i=0;i<count;i++)if(s.anchors[i].zone==Hand){
    // A replacement draw after a kan is a new tile, even if the hand
    // already contained a draw with the same value in the previous frame.
    if(s.anchors[i].draw&&(opened||additions))continue;
    hand(i,false);
   }
   // Reserve the two visible tiles of an ankan first. Otherwise its
   // anonymous outer backs can steal the red five from the centre.
   for(bool concealed:{false,true})for(int i=0;i<count;i++){
    auto &key=s.anchors[i];
    if(key.zone==Open&&!key.called&&source[i]<0&&
       (key.seat==0&&s.inst[i].face==35)==concealed)hand(i,false);
   }
  }
  next.clear();
  const float speed=s.info.fast?.46f:1.f;
  // Keep the contact cues shared with TableBeat. In a combined step use
  // the time left after the discard for the draw, rather than revealing
  // the next tile while the first one is still in flight.
  constexpr float dropMs=202,openMs=260,drawMs=165,dropAndDrawMs=345;
  auto delay=[speed](float ms){return int64_t(ms*speed*1e6f);};
  const int64_t drawDelay=delay(opened?openMs:additions?dropMs:0.f);
  for(int i=0;i<count;i++){
   const auto &key=s.anchors[i];
   const Instance &target=s.inst[i];
   Track tr{key,target,target,now};
   int j=source[i];
   int order=s.info.winner(key.seat);
   if(animate&&newWin&&order&&key.zone!=River){
    // WinStage and its sound cues use real time even in fast play.
    tr.from=s.standing[i];tr.settling=true;
    tr.start+=int64_t(190+85*(order-1))*1000000;
    tr.ms=500;
   }else if(animate&&j>=0){
    const Track &oldTrack=tracks[j];
    if(Track::same(oldTrack.to,target)||
       (Track::samePose(oldTrack.to,target)&&float(now-oldTrack.start)*1e-6f<oldTrack.ms)){
     // A selection accent must not restart an in-flight reveal.
     tr=oldTrack;tr.key=key;tr.to=target;
    }else{
     bool moving=false;
     tr.from=oldTrack.sample(now,moving);
     tr.unrack=oldTrack.key.zone==Hand&&key.seat!=0&&(key.zone==River||key.zone==Open);
     tr.releasing=oldTrack.key.zone==Hand&&key.seat==0&&(key.zone==River||key.zone==Open);
     bool reveal=tr.from.face==35&&target.face!=35;
     if(reveal){
      // Render the destination face from the very first frame, rolled
      // completely away so only the opaque amber bottom is visible.
      tr.from.face=target.face;tr.from.rollCos=-1;tr.from.rollSin=0;
     }
     if(key.zone==River&&oldTrack.key.zone==Hand){
      tr.ms=dropMs;
      tr.fromDraw=oldTrack.key.draw;
      const float d=tr.from.scale;
      if(tr.releasing){
       // Measure how far the finger has already extracted this exact
       // solid along the camera-parallel face. Do not lift it twice.
       const float centre=tr.from.z+(.66f*EyeSin+.31f*EyeCos)*d;
       const float up=EyeCos*tr.from.y+EyeSin*centre;
       const float raised=max(0.f,(up-Scene::frontBottom*Scene::frontDepth/Focal)/d-.66f);
       tr.pull=max(0.f,(tr.fromDraw?.85f:.54f)-EyeCos*raised)*d;
       const float lift=(tr.fromDraw?1.26f:1.43f)-EyeSin*raised;
       tr.lift=max(0.f,lift)*d*(1-Track::ease((raised-1.12f)/.40f));
       // Let the leading edge dip slightly in the direction of travel.
       tr.tilt=clamp((target.x-tr.from.x)/(3*d),-1.f,1.f)*(tr.fromDraw?.045f:.085f);
      }else{
       tr.pull=1.04f*d;
       tr.lift=tr.fromDraw?1.02f:1.25f;
      }
     }else if(key.zone==Open&&oldTrack.key.zone!=Open){
      tr.claimed=oldTrack.key.zone==River;
      if(tr.claimed){
       tr.from.marker=0;tr.from.accent=1; // Strip the river ring even at t=0.
       tr.ms=openMs;
       tr.lift=max(1.65f,target.scale*1.12f);
      }else{
       // The taken tile leads. Unfold the rest of the set in slot order;
       // an added kan lands on the exposed pon after its base settles.
       int order=key.slot%4;
       float wait=18.f+11.f*order;
       tr.start+=delay(wait);
       tr.ms=(target.z>0?openMs:200.f+7.f*order)-wait;
       tr.lift=max(1.12f,tr.from.scale*.89f);
      }
     }else if(key.zone==Hand&&oldTrack.key.draw&&!key.draw&&key.seat==0&&additions){
      const float slots=abs(tr.from.x-target.x)/target.scale;
      tr.start+=delay(118);
      tr.reinsert=true;
      tr.ms=clamp(90.f+9.f*(slots-1.f),90.f,200.f);
      tr.lift=target.scale*(slots>1.5f?.68f:.055f);
      tr.tilt=slots>1.5f?-.022f:0.f;
     }else{
      // Gold matches in melds and rivers are part of the same selection
      // gesture as the lifted hand tile. Settle them on the same frame.
      const bool selection=oldTrack.to.marker>=2||target.marker>=2;
      tr.ms=selection&&oldTrack.to.marker!=target.marker?100:137;
      if(key.zone==Hand&&(additions||opened)&&oldTrack.key.zone==Hand)
       tr.start+=delay(72);
     }
     if(key.zone==Open&&tr.unrack)tr.lift=max(tr.lift,tr.from.scale*1.62f);
     if(key.zone==Open&&tr.releasing)tr.lift=tr.from.scale*1.38f;
     tr.ms*=speed;
    }
   }else if(animate&&key.zone==Hand&&key.draw){
    // Enter from the open felt at the end of this seat's own local axis.
    float d=target.scale;
    // An opponent's draw comes from the table side of the rack and
    // straightens onto its narrow edge, never passing through a flat back.
    const bool hasMeld=any_of(s.anchors.begin(),s.anchors.end(),[&](const Anchor &a){
     return a.zone==Open&&a.seat==key.seat;
    });
    // Approach a full opponent rack from the inside of the table. At the
    // far corners this keeps the flying tile clear of the two HUD trays.
    const float side=hasMeld?.06f:key.seat==0?.24f:-.205f;
    const float inward=key.seat==0?.68f:1.15f;
    tr.from.x+=(side*target.ca-inward*target.sa)*d;
    tr.from.y+=(side*target.sa+inward*target.ca)*d;
    tr.from.z+=(key.seat==0?.22f:hasMeld?.48f:.18f)*d;
    tr.from.scale*=.96f;
    if(key.seat==0){
     tr.from.pitch=HandPitch*.78f;
     tr.from.rollCos=cosf(-.065f);tr.from.rollSin=sinf(-.065f);
    }else tr.from.pitch=target.pitch-.19f;
    tr.ms=(additions&&!opened?dropAndDrawMs-dropMs:drawMs)*speed;
    tr.start+=drawDelay;tr.entering=true;
   }
   // Direct manipulation must track the finger without easing behind it.
   if(s.info.dragPx>0&&target.marker==2)tr.ms=0;
   next.push_back(tr);
  }
  tracks.swap(next);
 }

 bool frame(Scene &s,int w,int h,const int *data,size_t len,int64_t now,bool enabled){
  bool continuous=enabled&&w==width&&h==height&&now>=previous&&!tracks.empty();
  if(data){
   s.update(w,h,data,len);
   retarget(s,now,continuous);
   width=w;height=h;
  }else require(w==width&&h==height&&!tracks.empty(),"missing initial frame");
  previous=now;
  bool active=sticks(s,now,continuous);
  for(size_t i=0;i<tracks.size();i++){
   auto &tr=tracks[i];
   if(!continuous)tr.ms=0;
   s.inst[i]=tr.sample(now,active);
   if(tr.entering&&tr.ms>0&&now<tr.start){
    // Cull both mesh and shadow without changing the physical pose used
    // when a rapid input retargets the draw before its scheduled start.
    s.inst[i].x=2048.f;
    s.inst[i].scale=.001f;
   }
  }
  return active;
 }
};
}
