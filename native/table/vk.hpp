#pragma once
#include "scene.hpp"
#include "shaders.h"
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>

namespace table {
#define VCHECK(expression) do { VkResult r0=(expression); if(r0!=VK_SUCCESS) \
 throw runtime_error(string(#expression)+" failed "+to_string(int(r0))); } while(0)
struct VkScene {
 const Scene &s;uint32_t w{},h{};
 VkSurfaceKHR surface{};
 VkSwapchainKHR chain{};
 VkSemaphore acquired{};
 VkFormat fmt{};
 struct Target {VkImageView view{};VkFramebuffer fb{};VkSemaphore ready{};};
 vector<Target> targets;
 VkInstance api{};VkPhysicalDevice card{};VkDevice dev{};uint32_t family=~0u;
 VkPhysicalDeviceMemoryProperties memory{};
 VkQueue queue{};VkCommandPool pool{};VkCommandBuffer cmd{};VkFence fence{};
 VkDescriptorSetLayout sl{};VkDescriptorPool dp{};VkDescriptorSet ds{};
 VkSampler sampler{};VkPipelineLayout layout{};
 VkShaderModule vs{},fs{};
 VkPipeline pipes[3]{};
 VkRenderPass rp{};
 struct Buffer{VkBuffer data{};VkDeviceMemory mem{};VkDeviceSize bytes{};};
 struct Image{VkImage data{};VkImageView view{};VkDeviceMemory mem{};};
 Buffer vertex,inst,inds,tmp;
 Image depth,texture,msColor;
 VkSampleCountFlagBits samples=VK_SAMPLE_COUNT_1_BIT;
 VkDeviceMemory alloc(VkMemoryRequirements r,VkMemoryPropertyFlags flags){
  for(uint32_t j=0;j<memory.memoryTypeCount;j++){
   if((r.memoryTypeBits&(1u<<j))&&(memory.memoryTypes[j].propertyFlags&flags)==flags){
    VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};a.allocationSize=r.size;a.memoryTypeIndex=j;
    VkDeviceMemory m;VCHECK(vkAllocateMemory(dev,&a,nullptr,&m));return m;
   }
  }
  require(false,"no memory type");return {};
 }
 void buffer(Buffer &b,VkDeviceSize bytes,VkBufferUsageFlags usage,const void* src=nullptr){
  b.bytes=bytes;
  VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};bi.size=bytes;bi.usage=usage;
  VCHECK(vkCreateBuffer(dev,&bi,nullptr,&b.data));
  VkMemoryRequirements r;vkGetBufferMemoryRequirements(dev,b.data,&r);
  b.mem=alloc(r,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
  VCHECK(vkBindBufferMemory(dev,b.data,b.mem,0));
  if(src){void *p;VCHECK(vkMapMemory(dev,b.mem,0,bytes,0,&p));memcpy(p,src,bytes);vkUnmapMemory(dev,b.mem);}
 }
 void destroy(Buffer b){vkDestroyBuffer(dev,b.data,nullptr);vkFreeMemory(dev,b.mem,nullptr);}
 void makeImage(Image &b,int width,int height,VkFormat fmt,VkImageUsageFlags usage,VkSampleCountFlagBits n=VK_SAMPLE_COUNT_1_BIT){

  VkImageCreateInfo ii{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
  ii.imageType=VK_IMAGE_TYPE_2D;ii.format=fmt;ii.extent={(uint32_t)width,(uint32_t)height,1};
  ii.mipLevels=1;ii.arrayLayers=1;ii.samples=n;ii.tiling=VK_IMAGE_TILING_OPTIMAL;ii.usage=usage;
  VCHECK(vkCreateImage(dev,&ii,nullptr,&b.data));VkMemoryRequirements r;vkGetImageMemoryRequirements(dev,b.data,&r);
  b.mem=alloc(r,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);VCHECK(vkBindImageMemory(dev,b.data,b.mem,0));
  VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};vi.image=b.data;vi.viewType=VK_IMAGE_VIEW_TYPE_2D;vi.format=fmt;
  vi.subresourceRange.aspectMask=fmt==VK_FORMAT_D16_UNORM?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT;
  vi.subresourceRange.levelCount=1;vi.subresourceRange.layerCount=1;
  VCHECK(vkCreateImageView(dev,&vi,nullptr,&b.view));
 }
 void barrier(VkImage image,VkImageLayout oldLayout,VkImageLayout newLayout,VkPipelineStageFlags src,VkPipelineStageFlags dst,VkAccessFlags from,VkAccessFlags to){
  VkImageMemoryBarrier m{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
  m.oldLayout=oldLayout;m.newLayout=newLayout;m.srcAccessMask=from;m.dstAccessMask=to;
  m.srcQueueFamilyIndex=m.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;m.image=image;
  m.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
  vkCmdPipelineBarrier(cmd,src,dst,0,0,nullptr,0,nullptr,1,&m);
 }
 void begin(){
  VCHECK(vkResetFences(dev,1,&fence));VCHECK(vkResetCommandPool(dev,pool,0));
  VkCommandBufferBeginInfo b{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};b.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;VCHECK(vkBeginCommandBuffer(cmd,&b));
 }
 void send(VkSemaphore ready={}){
  VCHECK(vkEndCommandBuffer(cmd));VkSubmitInfo sub{VK_STRUCTURE_TYPE_SUBMIT_INFO};
  VkPipelineStageFlags stage=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
  if(ready){
   sub.waitSemaphoreCount=1;sub.pWaitSemaphores=&acquired;sub.pWaitDstStageMask=&stage;
   sub.signalSemaphoreCount=1;sub.pSignalSemaphores=&ready;
  }
  sub.commandBufferCount=1;sub.pCommandBuffers=&cmd;VCHECK(vkQueueSubmit(queue,1,&sub,fence));
 }
 void wait(){VCHECK(vkWaitForFences(dev,1,&fence,VK_TRUE,5000000000ull));}
 void upload(){
  makeImage(texture,TW,TH,VK_FORMAT_R8G8B8A8_UNORM,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT);
  buffer(tmp,TW*TH*4,VK_BUFFER_USAGE_TRANSFER_SRC_BIT,s.pixels);
  begin();
  barrier(texture.data,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,VK_ACCESS_TRANSFER_WRITE_BIT);
  VkBufferImageCopy cp{};cp.imageExtent={TW,TH,1};cp.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
  vkCmdCopyBufferToImage(cmd,tmp.data,texture.data,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&cp);
  barrier(texture.data,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT);
  send();wait();destroy(tmp);tmp={};
  buffer(vertex,s.mesh.vertex.size()*sizeof(V),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,s.mesh.vertex.data());
  buffer(inst,MAX_TILES*sizeof(Instance),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
  buffer(inds,s.mesh.element.size()*2,VK_BUFFER_USAGE_INDEX_BUFFER_BIT,s.mesh.element.data());
 }
 void descriptors(){
  VkSamplerCreateInfo si{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};si.minFilter=si.magFilter=VK_FILTER_LINEAR;
  si.addressModeU=si.addressModeV=si.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
  VCHECK(vkCreateSampler(dev,&si,nullptr,&sampler));
  VkDescriptorSetLayoutBinding bind{0,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr};
  VkDescriptorSetLayoutCreateInfo li{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};li.bindingCount=1;li.pBindings=&bind;
  VCHECK(vkCreateDescriptorSetLayout(dev,&li,nullptr,&sl));
  const VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,1};
  VkDescriptorPoolCreateInfo pi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};pi.maxSets=1;pi.poolSizeCount=1;pi.pPoolSizes=&size;
  VCHECK(vkCreateDescriptorPool(dev,&pi,nullptr,&dp));
  VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};ai.descriptorPool=dp;ai.descriptorSetCount=1;ai.pSetLayouts=&sl;
  VCHECK(vkAllocateDescriptorSets(dev,&ai,&ds));
  VkDescriptorImageInfo tex{sampler,texture.view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
  VkWriteDescriptorSet wr{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};wr.dstSet=ds;wr.descriptorCount=1;wr.descriptorType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;wr.pImageInfo=&tex;
  vkUpdateDescriptorSets(dev,1,&wr,0,nullptr);
  VkPushConstantRange pr{VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Push)};
  VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
  pl.setLayoutCount=1;pl.pSetLayouts=&sl;pl.pushConstantRangeCount=1;pl.pPushConstantRanges=&pr;
  VCHECK(vkCreatePipelineLayout(dev,&pl,nullptr,&layout));
 }
 void target(){
  VkAttachmentDescription at[3]{};at[0].format=fmt;at[1].format=VK_FORMAT_D16_UNORM;
  for(int i=0;i<2;i++){
   at[i].samples=VK_SAMPLE_COUNT_1_BIT;at[i].loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
   at[i].storeOp=i?VK_ATTACHMENT_STORE_OP_DONT_CARE:VK_ATTACHMENT_STORE_OP_STORE;
   at[i].stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;at[i].stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
   at[i].initialLayout=VK_IMAGE_LAYOUT_UNDEFINED;
   at[i].finalLayout=i?VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL:VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
  }
  const bool aa=samples!=VK_SAMPLE_COUNT_1_BIT;
  at[1].samples=samples;
  if(aa){
   at[2]=at[0];at[2].loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
   at[0].samples=samples;at[0].storeOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
  }
  at[aa?2:0].finalLayout=VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
  VkAttachmentReference resolve{2,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
  VkAttachmentReference a{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL},b{1,at[1].finalLayout};
  VkSubpassDescription sub{};sub.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS;sub.colorAttachmentCount=1;
  sub.pColorAttachments=&a;if(aa)sub.pResolveAttachments=&resolve;sub.pDepthStencilAttachment=&b;
  VkSubpassDependency dep{};
  dep.srcSubpass=VK_SUBPASS_EXTERNAL;dep.dstSubpass=0;
  dep.srcStageMask=dep.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
  dep.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
  VkRenderPassCreateInfo ri{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};ri.attachmentCount=2+aa;ri.pAttachments=at;ri.subpassCount=1;ri.pSubpasses=&sub;
  ri.dependencyCount=1;ri.pDependencies=&dep;
  VCHECK(vkCreateRenderPass(dev,&ri,nullptr,&rp));
  uint32_t n=0;VCHECK(vkGetSwapchainImagesKHR(dev,chain,&n,nullptr));
  vector<VkImage> images(n);VCHECK(vkGetSwapchainImagesKHR(dev,chain,&n,images.data()));
  targets.resize(n);
  for(uint32_t i=0;i<n;++i){
   Target &t=targets[i];
   VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};vi.image=images[i];vi.viewType=VK_IMAGE_VIEW_TYPE_2D;vi.format=fmt;
   vi.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
   VCHECK(vkCreateImageView(dev,&vi,nullptr,&t.view));
   VkImageView views[]={aa?msColor.view:t.view,depth.view,t.view};
   VkFramebufferCreateInfo fi{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};fi.renderPass=rp;fi.attachmentCount=ri.attachmentCount;
   fi.pAttachments=views;fi.width=w;fi.height=h;fi.layers=1;
   VCHECK(vkCreateFramebuffer(dev,&fi,nullptr,&t.fb));
   VkSemaphoreCreateInfo si{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
   VCHECK(vkCreateSemaphore(dev,&si,nullptr,&t.ready));
  }
 }
 VkShaderModule shader(const uint32_t *p,size_t n){
  VkShaderModuleCreateInfo ci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};ci.codeSize=n;ci.pCode=p;
  VkShaderModule m;VCHECK(vkCreateShaderModule(dev,&ci,nullptr,&m));return m;
 }
 void pipeline(int pass){
  VkPipelineShaderStageCreateInfo stages[]={{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO},{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO}};
  stages[0].stage=VK_SHADER_STAGE_VERTEX_BIT;stages[0].module=vs;stages[0].pName="main";
  stages[1].stage=VK_SHADER_STAGE_FRAGMENT_BIT;stages[1].module=fs;stages[1].pName="main";
  VkVertexInputBindingDescription b[]={{0,sizeof(V),VK_VERTEX_INPUT_RATE_VERTEX},{1,sizeof(Instance),VK_VERTEX_INPUT_RATE_INSTANCE}};
  VkVertexInputAttributeDescription a[5];
  for(uint32_t i=0;i<4;i++)a[i]={i,i/2,VK_FORMAT_R32G32B32A32_SFLOAT,(i%2)*16u};
  a[4]={4,1,VK_FORMAT_R32G32B32A32_SFLOAT,32};
  VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
  vi.vertexBindingDescriptionCount=2;vi.pVertexBindingDescriptions=b;vi.vertexAttributeDescriptionCount=5;vi.pVertexAttributeDescriptions=a;
  VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};ia.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
  VkViewport vp{0,0,float(w),float(h),0,1};VkRect2D sc{{0,0},{(uint32_t)w,(uint32_t)h}};
  VkPipelineViewportStateCreateInfo viewport{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
  viewport.viewportCount=viewport.scissorCount=1;viewport.pViewports=&vp;viewport.pScissors=&sc;
  VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
  rs.polygonMode=VK_POLYGON_MODE_FILL;rs.cullMode=VK_CULL_MODE_BACK_BIT;rs.frontFace=VK_FRONT_FACE_COUNTER_CLOCKWISE;rs.lineWidth=1;
  VkPipelineDepthStencilStateCreateInfo dd{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
  dd.depthTestEnable=dd.depthWriteEnable=pass==2;dd.depthCompareOp=VK_COMPARE_OP_LESS;
  VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};ms.rasterizationSamples=samples;
  VkPipelineColorBlendAttachmentState blend{};blend.colorWriteMask=0xf;
  blend.blendEnable=pass==1;blend.srcColorBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
  blend.srcAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
  blend.dstAlphaBlendFactor=blend.dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
  VkPipelineColorBlendStateCreateInfo bc{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};bc.attachmentCount=1;bc.pAttachments=&blend;
  VkGraphicsPipelineCreateInfo gp{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};gp.stageCount=2;gp.pStages=stages;
  gp.pVertexInputState=&vi;gp.pInputAssemblyState=&ia;gp.pViewportState=&viewport;
  gp.pRasterizationState=&rs;gp.pMultisampleState=&ms;gp.pColorBlendState=&bc;gp.pDepthStencilState=&dd;
  gp.layout=layout;gp.renderPass=rp;VCHECK(vkCreateGraphicsPipelines(dev,VK_NULL_HANDLE,1,&gp,nullptr,&pipes[pass]));
 }
 explicit VkScene(const Scene& in):s(in){}
 void init(ANativeWindow *window){
  VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};app.pApplicationName="RiichiTable";app.apiVersion=VK_API_VERSION_1_0;
  const char *ext[]={VK_KHR_SURFACE_EXTENSION_NAME,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
  VkInstanceCreateInfo ai{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};ai.pApplicationInfo=&app;
  ai.enabledExtensionCount=2;ai.ppEnabledExtensionNames=ext;
  VCHECK(vkCreateInstance(&ai,nullptr,&api));
  VkAndroidSurfaceCreateInfoKHR sci{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};sci.window=window;
  VCHECK(vkCreateAndroidSurfaceKHR(api,&sci,nullptr,&surface));
  uint32_t n=0;VCHECK(vkEnumeratePhysicalDevices(api,&n,nullptr));require(n>0,"no Vulkan device");
  vector<VkPhysicalDevice> cards(n);VCHECK(vkEnumeratePhysicalDevices(api,&n,cards.data()));card=cards[0];
  VkPhysicalDeviceProperties props;vkGetPhysicalDeviceProperties(card,&props);
  vkGetPhysicalDeviceMemoryProperties(card,&memory);
  vkGetPhysicalDeviceQueueFamilyProperties(card,&n,nullptr);vector<VkQueueFamilyProperties> propsQ(n);
  vkGetPhysicalDeviceQueueFamilyProperties(card,&n,propsQ.data());
  for(uint32_t i=0;i<n;i++)if(propsQ[i].queueFlags&VK_QUEUE_GRAPHICS_BIT){
   VkBool32 supported=0;VCHECK(vkGetPhysicalDeviceSurfaceSupportKHR(card,i,surface,&supported));
   if(supported){family=i;break;}
  }
  require(family!=~0u,"no graphics queue");
  if(props.limits.framebufferColorSampleCounts&props.limits.framebufferDepthSampleCounts&VK_SAMPLE_COUNT_4_BIT)
   samples=VK_SAMPLE_COUNT_4_BIT;
  float priority=1;
  VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};qi.queueFamilyIndex=family;qi.queueCount=1;qi.pQueuePriorities=&priority;
  VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};di.pQueueCreateInfos=&qi;di.queueCreateInfoCount=1;
  const char *swap=VK_KHR_SWAPCHAIN_EXTENSION_NAME;
  di.enabledExtensionCount=1;di.ppEnabledExtensionNames=&swap;
  VCHECK(vkCreateDevice(card,&di,nullptr,&dev));vkGetDeviceQueue(dev,family,0,&queue);
  VkCommandPoolCreateInfo ci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};ci.queueFamilyIndex=family;
  VCHECK(vkCreateCommandPool(dev,&ci,nullptr,&pool));
  VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};ca.commandPool=pool;ca.commandBufferCount=1;
  VCHECK(vkAllocateCommandBuffers(dev,&ca,&cmd));VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
  VCHECK(vkCreateFence(dev,&fi,nullptr,&fence));
  upload();descriptors();
  VkSemaphoreCreateInfo si{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
  VCHECK(vkCreateSemaphore(dev,&si,nullptr,&acquired));
  vs=shader(vk_vert,sizeof(vk_vert));fs=shader(vk_frag,sizeof(vk_frag));
 }
 void destroy(Image &im){
  vkDestroyImageView(dev,im.view,nullptr);vkDestroyImage(dev,im.data,nullptr);vkFreeMemory(dev,im.mem,nullptr);im={};
 }
 void releaseTargets(){
  vkDeviceWaitIdle(dev);
  for(auto &p:pipes){vkDestroyPipeline(dev,p,nullptr);p={};}
  for(auto &t:targets){
   vkDestroyFramebuffer(dev,t.fb,nullptr);vkDestroyImageView(dev,t.view,nullptr);vkDestroySemaphore(dev,t.ready,nullptr);
  }
  targets.clear();
  vkDestroyRenderPass(dev,rp,nullptr);rp={};
  destroy(depth);destroy(msColor);
  vkDestroySwapchainKHR(dev,chain,nullptr);chain={};
 }
 void resize(uint32_t width,uint32_t height){
  if(chain)releaseTargets();
  VkSurfaceCapabilitiesKHR caps{};
  VCHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(card,surface,&caps));
  uint32_t n=0;VCHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(card,surface,&n,nullptr));
  require(n,"no surface formats");
  vector<VkSurfaceFormatKHR> formats(n);
  VCHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(card,surface,&n,formats.data()));
  auto f=formats.front();
  for(auto x:formats)if(x.format==VK_FORMAT_R8G8B8A8_UNORM){f=x;break;}
  fmt=f.format;
  VkSwapchainCreateInfoKHR ci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
  ci.surface=surface;ci.minImageCount=caps.minImageCount+1;
  if(caps.maxImageCount)ci.minImageCount=min(ci.minImageCount,caps.maxImageCount);
  w=width;h=height;
  ci.imageFormat=fmt;ci.imageColorSpace=f.colorSpace;ci.imageExtent={w,h};ci.imageArrayLayers=1;
  ci.imageUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
  ci.preTransform=VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
  ci.compositeAlpha=caps.supportedCompositeAlpha&VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR?
   VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR:VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
  ci.presentMode=VK_PRESENT_MODE_FIFO_KHR;ci.clipped=VK_TRUE;
  VCHECK(vkCreateSwapchainKHR(dev,&ci,nullptr,&chain));
  if(samples!=VK_SAMPLE_COUNT_1_BIT)makeImage(msColor,w,h,fmt,VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_TRANSIENT_ATTACHMENT_BIT,samples);
  makeImage(depth,w,h,VK_FORMAT_D16_UNORM,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT|VK_IMAGE_USAGE_TRANSIENT_ATTACHMENT_BIT,samples);
  target();
  for(int j=0;j<3;j++)pipeline(j);
 }
 void draw(uint32_t width,uint32_t height){
  // One frame in flight. Only reuse a presentation semaphore for its own image.
  wait();
  if(width!=w||height!=h)resize(width,height);
  uint32_t index;
  auto status=vkAcquireNextImageKHR(dev,chain,5000000000ull,acquired,VK_NULL_HANDLE,&index);
  if(status==VK_ERROR_OUT_OF_DATE_KHR){
   resize(width,height);
   status=vkAcquireNextImageKHR(dev,chain,5000000000ull,acquired,VK_NULL_HANDLE,&index);
  }
  if(status!=VK_SUBOPTIMAL_KHR)VCHECK(status);
  auto &t=targets[index];
  void *data=nullptr;
  VCHECK(vkMapMemory(dev,inst.mem,0,inst.bytes,0,&data));
  memcpy(data,s.inst.data(),s.inst.size()*sizeof(Instance));vkUnmapMemory(dev,inst.mem);
  begin();
  const Push &p=s.camera;
  VkClearValue values[2]{};values[1].depthStencil={1,0};
  VkRenderPassBeginInfo rpInfo{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};rpInfo.renderPass=rp;rpInfo.framebuffer=t.fb;
  rpInfo.renderArea.extent={(uint32_t)w,(uint32_t)h};rpInfo.clearValueCount=2;rpInfo.pClearValues=values;
  vkCmdBeginRenderPass(cmd,&rpInfo,VK_SUBPASS_CONTENTS_INLINE);
  VkBuffer bb[]={vertex.data,inst.data};VkDeviceSize offsets[]={0,0};
  vkCmdBindVertexBuffers(cmd,0,2,bb,offsets);vkCmdBindIndexBuffer(cmd,inds.data,0,VK_INDEX_TYPE_UINT16);
  vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&ds,0,nullptr);
  vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(p),&p);
  for(int j=0;j<3;j++){
   vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipes[j]);const Range r=s.ranges[j];
   vkCmdDrawIndexed(cmd,r.count,j==0?1:s.inst.size(),r.first,0,0);
  }
  // The fixed instrument uses the same depth attachment and pipeline as tiles.
  if(s.showMeter)vkCmdDrawIndexed(cmd,s.ranges[3].count,1,s.ranges[3].first,0,0);
  vkCmdEndRenderPass(cmd);
  send(t.ready);
  VkPresentInfoKHR info{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
  info.waitSemaphoreCount=1;info.pWaitSemaphores=&t.ready;
  info.swapchainCount=1;info.pSwapchains=&chain;info.pImageIndices=&index;
  status=vkQueuePresentKHR(queue,&info);
  if(status==VK_ERROR_OUT_OF_DATE_KHR)w=0;
  else if(status!=VK_SUBOPTIMAL_KHR)VCHECK(status);
 }
 ~VkScene(){
  if(dev){
  releaseTargets();
  vkDestroySemaphore(dev,acquired,nullptr);
  vkDestroyShaderModule(dev,vs,nullptr);vkDestroyShaderModule(dev,fs,nullptr);
  vkDestroyPipelineLayout(dev,layout,nullptr);vkDestroyDescriptorPool(dev,dp,nullptr);vkDestroyDescriptorSetLayout(dev,sl,nullptr);
  vkDestroySampler(dev,sampler,nullptr);destroy(inds);destroy(vertex);destroy(inst);
  destroy(tmp);destroy(texture);
  vkDestroyFence(dev,fence,nullptr);vkDestroyCommandPool(dev,pool,nullptr);vkDestroyDevice(dev,nullptr);
  }
  if(surface)vkDestroySurfaceKHR(api,surface,nullptr);
  if(api)vkDestroyInstance(api,nullptr);
 }
};

#undef VCHECK
}
