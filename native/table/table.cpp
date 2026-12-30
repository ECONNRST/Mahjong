#include <android/native_window_jni.h>
#include <android/log.h>
#include <memory>
#include "vk.hpp"
#include "gl.hpp"
#include "motion.hpp"

namespace table {
using Window=unique_ptr<ANativeWindow,decltype(&ANativeWindow_release)>;

// Kotlin owns the direct buffer and serializes calls on its rendering thread.
struct Renderer {
 Window window;
 Scene scene;
 Motion motion;
 unique_ptr<VkScene> vk;
 unique_ptr<Gles> gl;

 Renderer(Window win,const uint8_t *pixels,bool forceGles):window(std::move(win)),scene(pixels){
  if(forceGles){
   startGles();
   return;
  }
  try {
   vk=make_unique<VkScene>(scene);
   vk->init(window.get());
  } catch(const exception &e){fallback(e);}
 }
 void fallback(const exception &e){
  __android_log_print(ANDROID_LOG_WARN,"RiichiTable","Vulkan failed (%s), trying GLES",e.what());
  vk.reset();
  startGles();
 }
 void startGles(){
  auto next=make_unique<Gles>(scene);
  next->init(window.get());
  gl=std::move(next);
 }
 void present(int w,int h){
  if(vk){
   try {vk->draw(w,h);return;}
   catch(const exception &e){fallback(e);}
  }
  require(bool(gl),"no table renderer");
  gl->draw(w,h);
 }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_riichi_table_TableNative_create(JNIEnv *env,jobject,jobject surface,jobject atlas,jint w,jint h,jboolean forceGles){
 using namespace table;
 try {
  require(surface&&atlas&&w==TW&&h==TH,"invalid surface or atlas size");
  auto pixels=static_cast<const uint8_t*>(env->GetDirectBufferAddress(atlas));
  require(pixels&&env->GetDirectBufferCapacity(atlas)>=TW*TH*4,"invalid RGBA buffer");
  Window win(ANativeWindow_fromSurface(env,surface),ANativeWindow_release);
  require(bool(win),"invalid native window");
  return reinterpret_cast<jlong>(new Renderer(std::move(win),pixels,forceGles==JNI_TRUE));
 } catch(const exception &e){
  __android_log_print(ANDROID_LOG_ERROR,"RiichiTable","create failed: %s",e.what());
  return 0;
 }
}

static jfloatArray render(JNIEnv *env,jlong handle,jint w,jint h,jintArray data,
                          jlong now,bool enabled,bool includeStatus){
 using namespace table;
 try {
  require(handle&&w>0&&h>0&&(data||includeStatus),"invalid frame");
  auto *renderer=reinterpret_cast<Renderer*>(handle);
  jint frame[512];
  jsize count=data?env->GetArrayLength(data):0;
  require(count<=512,"frame too large");
  if(data){
   env->GetIntArrayRegion(data,0,count,frame);
   if(env->ExceptionCheck())return nullptr;
  }
  Scene &s=renderer->scene;
  const bool active=renderer->motion.frame(s,w,h,data?frame:nullptr,count,now,enabled);
  renderer->present(w,h);
  jsize n=jsize(s.result.size());
  auto out=env->NewFloatArray(n+includeStatus);
  if(out){
   env->SetFloatArrayRegion(out,0,n,s.result.data());
   const jfloat status=active?1.f:0.f;
   if(includeStatus)env->SetFloatArrayRegion(out,n,1,&status);
  }
  return out;
 } catch(const exception &e){
  __android_log_print(ANDROID_LOG_ERROR,"RiichiTable","draw failed: %s",e.what());
  return env->NewFloatArray(0);
 }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_dev_riichi_table_TableNative_draw(JNIEnv *env,jobject,jlong handle,jint w,jint h,jintArray data){
 return render(env,handle,w,h,data,0,false,false);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_dev_riichi_table_TableNative_animate(JNIEnv *env,jobject,jlong handle,jint w,jint h,jintArray data,
                                          jlong frameNanos,jboolean motion){
 return render(env,handle,w,h,data,frameNanos,motion,true);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_riichi_table_TableNative_destroy(JNIEnv*,jobject,jlong handle){
 delete reinterpret_cast<table::Renderer*>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_riichi_table_TableNative_backend(JNIEnv *env,jobject,jlong handle){
 auto *r=reinterpret_cast<table::Renderer*>(handle);
 return env->NewStringUTF(r&&r->vk?"Vulkan":r&&r->gl?"OpenGL ES 3":"Unavailable");
}
