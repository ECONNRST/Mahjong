#pragma once
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include "scene.hpp"
#include "shaders.h"
namespace table {
struct Gles {
 const Scene &s;
 EGLDisplay dpy=EGL_NO_DISPLAY;
 EGLSurface surface=EGL_NO_SURFACE;
 EGLContext ctx=EGL_NO_CONTEXT;
 GLuint program=0,vao=0,buf[3]={},atlas=0;
 GLint loc=-1,digitLoc=-1,seatLoc=-1,roundLoc=-1,landingLoc=-1,lensLoc=-1;
 EGLint lastW=0,lastH=0;
 static GLuint shader(GLenum tp,const char* str){
  GLuint id=glCreateShader(tp);glShaderSource(id,1,&str,nullptr);glCompileShader(id);
  GLint ok=0;glGetShaderiv(id,GL_COMPILE_STATUS,&ok);
  if(!ok){char log[2048]={};glGetShaderInfoLog(id,sizeof(log),nullptr,log);throw runtime_error(log);}
  return id;
 }
 explicit Gles(const Scene &in):s(in){}
 void init(ANativeWindow *window){
  dpy=eglGetDisplay(EGL_DEFAULT_DISPLAY);require(eglInitialize(dpy,nullptr,nullptr),"eglInitialize");
  EGLint count=0;EGLConfig config{};
  for(EGLint samples:{4,0}){
   const EGLint ca[]={EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_RENDERABLE_TYPE,0x0040,
    EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,
    EGL_DEPTH_SIZE,16,EGL_SAMPLES,samples,EGL_NONE};
   if(eglChooseConfig(dpy,ca,&config,1,&count)&&count)break;
  }
  require(count>0,"ES3 config");
  const EGLint co[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};
  ctx=eglCreateContext(dpy,config,EGL_NO_CONTEXT,co);
  require(ctx!=EGL_NO_CONTEXT,"eglCreateContext");
  surface=eglCreateWindowSurface(dpy,config,window,nullptr);
  require(surface!=EGL_NO_SURFACE&&eglMakeCurrent(dpy,surface,surface,ctx),"eglMakeCurrent");
  // Initial size is a hint only, in case the window changes during upload.
  eglQuerySurface(dpy,surface,EGL_WIDTH,&lastW);
  eglQuerySurface(dpy,surface,EGL_HEIGHT,&lastH);
  GLuint v=shader(GL_VERTEX_SHADER,es_vert),f=shader(GL_FRAGMENT_SHADER,es_frag);
  program=glCreateProgram();glAttachShader(program,v);glAttachShader(program,f);glLinkProgram(program);
  GLint ok;glGetProgramiv(program,GL_LINK_STATUS,&ok);
  if(!ok){char log[2048]={};glGetProgramInfoLog(program,sizeof(log),nullptr,log);throw runtime_error(log);}
  glDeleteShader(v);glDeleteShader(f);glUseProgram(program);
  loc=glGetUniformLocation(program,"param");glUniform1i(glGetUniformLocation(program,"atlas"),0);
  digitLoc=glGetUniformLocation(program,"scoreDigits");
  seatLoc=glGetUniformLocation(program,"seatFlags");
  roundLoc=glGetUniformLocation(program,"roundGlyphs");
  lensLoc=glGetUniformLocation(program,"lens");
  landingLoc=glGetUniformLocation(program,"landing");
  glGenTextures(1,&atlas);glBindTexture(GL_TEXTURE_2D,atlas);glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,TW,TH);
  glTexSubImage2D(GL_TEXTURE_2D,0,0,0,TW,TH,GL_RGBA,GL_UNSIGNED_BYTE,s.pixels);
  glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
  for(auto coord:{GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T})glTexParameteri(GL_TEXTURE_2D,coord,GL_CLAMP_TO_EDGE);
  glGenVertexArrays(1,&vao);glBindVertexArray(vao);glGenBuffers(3,buf);
  glBindBuffer(GL_ARRAY_BUFFER,buf[0]);glBufferData(GL_ARRAY_BUFFER,s.mesh.vertex.size()*sizeof(V),s.mesh.vertex.data(),GL_STATIC_DRAW);
  for(int a=0;a<2;a++){
   glEnableVertexAttribArray(a);glVertexAttribPointer(a,4,GL_FLOAT,GL_FALSE,sizeof(V),(const void*)(uintptr_t)(16*a));
  }
  glBindBuffer(GL_ARRAY_BUFFER,buf[1]);glBufferData(GL_ARRAY_BUFFER,MAX_TILES*sizeof(Instance),nullptr,GL_STREAM_DRAW);
  for(int a=0;a<3;a++){
   glEnableVertexAttribArray(a+2);glVertexAttribPointer(a+2,4,GL_FLOAT,GL_FALSE,sizeof(Instance),(const void*)(uintptr_t)(16*a));glVertexAttribDivisor(a+2,1);
  }
  glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,buf[2]);glBufferData(GL_ELEMENT_ARRAY_BUFFER,s.mesh.element.size()*2,s.mesh.element.data(),GL_STATIC_DRAW);
  glDisable(GL_DITHER);
  glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA);
  glEnable(GL_CULL_FACE);glCullFace(GL_BACK);glFrontFace(GL_CCW);
  require(glGetError()==GL_NO_ERROR,"ES3 init");
 }
 void draw(int w,int h){
  // Android can report the previous back buffer's size until the first
  // swap. The camera and HUD already use the SurfaceHolder dimensions.
  const bool resized=lastW!=w||lastH!=h;
  glBindBuffer(GL_ARRAY_BUFFER,buf[1]);
  glBufferSubData(GL_ARRAY_BUFFER,0,s.inst.size()*sizeof(Instance),s.inst.data());
  glUniform4f(loc,s.camera.sx,s.camera.sy,s.camera.offset,s.camera.meterSize);
  glUniform4iv(digitLoc,1,s.camera.digits);
  glUniform4iv(seatLoc,1,s.camera.seat);
  glUniform4iv(roundLoc,1,s.camera.round);
  glUniform4fv(lensLoc,1,s.camera.lens);
  glUniform4fv(landingLoc,1,s.camera.landing);
  present(w,h);
  // A driver that held the old buffer only dequeues the new one on swap.
  // Replay the same sample once: an idle table has no next animation tick.
  if(resized)present(w,h);
  lastW=w;lastH=h;
 }
 void present(int w,int h){
  glViewport(0,0,w,h);
  glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
  auto emit=[&](int k,int n){auto r=s.ranges[k];glDrawElementsInstanced(GL_TRIANGLES,r.count,GL_UNSIGNED_SHORT,(void*)(uintptr_t)(r.first*2),n);};
  glDisable(GL_DEPTH_TEST);glDisable(GL_BLEND);emit(0,1);
  glEnable(GL_BLEND);emit(1,s.inst.size());
  glDisable(GL_BLEND);glEnable(GL_DEPTH_TEST);emit(2,s.inst.size());
  if(s.showMeter)emit(3,1);
  const GLenum dead=GL_DEPTH;glInvalidateFramebuffer(GL_FRAMEBUFFER,1,&dead);
  require(glGetError()==GL_NO_ERROR&&eglSwapBuffers(dpy,surface),"ES3 swap");
 }
 ~Gles(){
  if(dpy==EGL_NO_DISPLAY)return;
  if(ctx!=EGL_NO_CONTEXT && eglGetCurrentContext()==ctx)
   eglMakeCurrent(dpy,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
  if(surface!=EGL_NO_SURFACE)eglDestroySurface(dpy,surface);
  if(ctx!=EGL_NO_CONTEXT)eglDestroyContext(dpy,ctx);
  eglTerminate(dpy);
 }
};
}
