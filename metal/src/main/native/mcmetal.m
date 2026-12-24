// Thin C surface over Metal for the Java backend (called through java.lang.foreign).
// Objects cross the boundary as retained pointers; Java owns them and hands them back to mc_release.
// Built without ARC so ownership is explicit. Hot encoder calls allocate nothing, so they need no autorelease pool.
#include <stdatomic.h>
#import "mcmetal.h"
#import <CoreVideo/CoreVideo.h>
#import <QuartzCore/CAMetalLayer.h>
#import <QuartzCore/CABase.h>
#include <mach/mach_time.h>
#include <sys/event.h>
#include <math.h>
#include <os/lock.h>
#include <stdio.h>
#include <string.h>
#include <sys/time.h>
#include <unistd.h>

#define FAN_PRIMITIVE 5
#define FAN_MAX_VERTICES 65536  // vanilla fans are 10-18 vertices (sky, sunrise, debug shapes)

static void copyError(NSError *e, char *err, int cap) {
	if (err && cap > 0) strlcpy(err, e ? e.description.UTF8String : "unknown error", cap);
}

static NSString *presentSource = @
	"#include <metal_stdlib>\n"
	"using namespace metal;\n"
	"struct V { float4 pos [[position]]; float2 uv; };\n"
	"vertex V present_vs(uint id [[vertex_id]]) {\n"
	"  float2 p = float2((id << 1) & 2, id & 2);\n"
	"  V v; v.pos = float4(p * 2.0 - 1.0, 0.0, 1.0); v.uv = p; return v;\n"   // uv.y = 0 at the bottom: row 0 is the scene's bottom row
	"}\n"
	"fragment float4 present_fs(V v [[stage_in]], texture2d<float> t [[texture(0)]], sampler s [[sampler(0)]]) {\n"
	"  return t.sample(s, v.uv);\n"
	"}\n"
	"struct Clear { float4 color; float depth; };\n"
	"vertex float4 clear_vs(uint id [[vertex_id]], constant Clear &c [[buffer(0)]]) {\n"
	"  float2 p = float2((id << 1) & 2, id & 2);\n"
	"  return float4(p * 2.0 - 1.0, c.depth, 1.0);\n"
	"}\n"
	"fragment float4 clear_fs(constant Clear &c [[buffer(0)]]) { return c.color; }\n";

Ctx *mc_create(char *name, int nameCap, char *err, int errCap) {
	@autoreleasepool {
		id<MTLDevice> device = MTLCreateSystemDefaultDevice();
		if (!device) { copyError(nil, err, errCap); return NULL; }
		NSError *e = nil;
		id<MTLLibrary> lib = [device newLibraryWithSource:presentSource options:nil error:&e];
		if (!lib) { copyError(e, err, errCap); return NULL; }
		MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
		pd.vertexFunction = [[lib newFunctionWithName:@"present_vs"] autorelease];
		pd.fragmentFunction = [[lib newFunctionWithName:@"present_fs"] autorelease];
		pd.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
		id<MTLRenderPipelineState> present = [device newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!present) { copyError(e, err, errCap); return NULL; }
		MTLSamplerDescriptor *sd = [[MTLSamplerDescriptor new] autorelease];
		sd.minFilter = sd.magFilter = MTLSamplerMinMagFilterNearest;
		MTLDepthStencilDescriptor *dd = [[MTLDepthStencilDescriptor new] autorelease];
		dd.depthCompareFunction = MTLCompareFunctionAlways;

		Ctx *ctx = calloc(1, sizeof(Ctx));
		ctx->device = device;
		ctx->queue = [device newCommandQueueWithMaxCommandBufferCount:64];
		ctx->builtins = lib;
		ctx->present = present;
		ctx->presentSampler = [device newSamplerStateWithDescriptor:sd];
		ctx->clearPipelines = [NSMutableDictionary new];
		ctx->depthKeep = [device newDepthStencilStateWithDescriptor:dd];
		dd.depthWriteEnabled = YES;
		ctx->depthWrite = [device newDepthStencilStateWithDescriptor:dd];
		ctx->fanIndices = [device newBufferWithLength:(FAN_MAX_VERTICES - 2) * 3 * sizeof(uint32_t) options:MTLResourceStorageModeShared];
		uint32_t *fan = ctx->fanIndices.contents;
		for (uint32_t k = 0; k < FAN_MAX_VERTICES - 2; k++) {
			fan[k * 3] = 0;
			fan[k * 3 + 1] = k + 1;
			fan[k * 3 + 2] = k + 2;
		}
		strlcpy(name, device.name.UTF8String, nameCap);
		return ctx;
	}
}

uint64_t mc_max_buffer_length(Ctx *ctx) { return ctx->device.maxBufferLength; }
void mc_release(id obj) {
	mc_res_release(obj);
}

// ---- residency for every resource (-Dmcopt.metal.residencyAll; C1 in METAL4-PLAN.md) ----
// Metal 4 makes nothing resident on its own: every buffer and texture a command buffer touches must be in a residency set its queue
// or the command buffer carries. Here every allocation of the backend and our terrain joins one set that the queues carry. On Metal 3
// the set only adds to the automatic residency (whatever isn't in it is made resident as before), so it lands, and is checked, on
// Metal 3 first. The set holds a reference to each allocation (checked: retainCount 1 -> 2 at addAllocation), so an allocation
// leaves it at its owner's last release: mc_res_release releases, and if the set's reference is then the only one left, removes it
// (which frees it); if someone else still holds it (a command buffer in flight, a texture made over the buffer) it waits in `pending`
// and each flush looks again. Changes are committed once, at the next command buffer commit. Views and textures over buffers aren't
// added (their parent is); debug-only allocations (gpuCount, passTest, rec, mccap) stay out.
static id<MTLResidencySet> resAll;
static CFMutableSetRef resMembers;  // added and not yet removed, by identity
static NSMutableArray *resPending;  // released by their owner, still held by someone besides the set
static os_unfair_lock resLock = OS_UNFAIR_LOCK_INIT;
static int resDirty;

static void resRemoveLocked(id a) {
	CFSetRemoveValue(resMembers, a);
	[resAll removeAllocation:a];  // drops the set's reference: the allocation is freed here or at the commit
	resDirty = 1;
}

int mc_res_enable(Ctx *ctx) {
	if (resAll) return 1;
	@autoreleasepool {
		MTLResidencySetDescriptor *d = [[MTLResidencySetDescriptor new] autorelease];
		d.label = @"mcopt all";
		d.initialCapacity = 4096;
		resAll = [ctx->device newResidencySetWithDescriptor:d error:nil];
	}
	if (!resAll) return 0;
	resMembers = CFSetCreateMutable(NULL, 0, NULL);
	resPending = [NSMutableArray new];
	[ctx->queue addResidencySet:resAll];
	mc_res_add(ctx->fanIndices);
	mc_res_flush();
	return 1;
}

void mc_res_add(id<MTLAllocation> allocation) {
	if (!resAll || !allocation) return;
	os_unfair_lock_lock(&resLock);
	if (!CFSetContainsValue(resMembers, allocation)) {
		CFSetAddValue(resMembers, allocation);
		[resAll addAllocation:allocation];
		resDirty = 1;
	}
	os_unfair_lock_unlock(&resLock);
}

void mc_res_release(id obj) {
	if (!obj) return;
	if (!resAll) {
		[obj release];
		return;
	}
	os_unfair_lock_lock(&resLock);
	if (!CFSetContainsValue(resMembers, obj)) {
		os_unfair_lock_unlock(&resLock);
		[obj release];
		return;
	}
	[obj release];
	if ([obj retainCount] == 1) resRemoveLocked(obj);  // only the set's reference is left
	else [resPending addObject:obj];  // (the array's reference: retainCount 1 again means only the set and the array)
	os_unfair_lock_unlock(&resLock);
}

void mc_res_flush(void) {
	if (!resAll) return;
	os_unfair_lock_lock(&resLock);
	for (NSInteger i = (NSInteger) resPending.count - 1; i >= 0; i--) {
		id a = resPending[(NSUInteger) i];
		if ([a retainCount] > 2) continue;  // the set's, the array's, and someone else's
		resRemoveLocked(a);
		[resPending removeObjectAtIndex:(NSUInteger) i];
	}
	if (resDirty) {
		[resAll commit];
		resDirty = 0;
	}
	os_unfair_lock_unlock(&resLock);
}

// Adds the set to a queue made later (the present queue).
static void resOnQueue(id<MTLCommandQueue> queue) {
	if (resAll) [queue addResidencySet:resAll];
}


// ---- resources ----

// -Dmcopt.metal.residentAnim: sprite animation frame textures in a residency set of their own that the queue carries, so they stay wired
// between the ticks that sample them (else their idle pages get compressed and the next tick's first pass waits for them). add 1 adds,
// 0 removes (before the texture's release). Returns 0 if residency sets aren't available.
static id<MTLResidencySet> animSet;
int mc_texture_resident(Ctx *ctx, id<MTLTexture> texture, int add) {
	static dispatch_once_t once;
	dispatch_once(&once, ^{
		@autoreleasepool {
			MTLResidencySetDescriptor *d = [[MTLResidencySetDescriptor new] autorelease];
			d.label = @"mcopt animation frames";
			animSet = [ctx->device newResidencySetWithDescriptor:d error:nil];
		}
		if (animSet) [ctx->queue addResidencySet:animSet];
	});
	if (!animSet || !texture) return 0;
	if (add) [animSet addAllocation:texture];
	else [animSet removeAllocation:texture];
	[animSet commit];
	if (add) [animSet requestResidency];
	return 1;
}

id<MTLBuffer> mc_buffer_new(Ctx *ctx, uint64_t size) {
	// Whole-buffer uniform bindings read the MSL struct's 16-byte-aligned size: allocate a multiple of 16 (zeros past the
	// caller's size, which the Java side keeps as the buffer's logical size).
	size = (size + 15) & ~(uint64_t) 15;
	// Unified memory: shared storage is both the CPU mapping and what the GPU reads. No staging copies.
	id<MTLBuffer> b = [ctx->device newBufferWithLength:size options:MTLResourceStorageModeShared];
	mc_res_add(b);
	return b;
}
void *mc_buffer_contents(id<MTLBuffer> buffer) { return buffer.contents; }

id<MTLTexture> mc_texture_new(Ctx *ctx, int format, int width, int height, int layers, int mips, int usage, int cube) {
	@autoreleasepool {
		MTLTextureDescriptor *d = [[MTLTextureDescriptor new] autorelease];
		d.textureType = cube ? MTLTextureTypeCube : MTLTextureType2D;
		d.pixelFormat = (MTLPixelFormat) format;
		d.width = width;
		d.height = height;
		d.mipmapLevelCount = mips;
		d.usage = (MTLTextureUsage) usage;
		d.storageMode = MTLStorageModePrivate;
		(void) layers;  // cubes carry their 6 faces implicitly; arrays aren't used by the game yet
		id<MTLTexture> t = [ctx->device newTextureWithDescriptor:d];
		mc_res_add(t);
		return t;
	}
}

id<MTLTexture> mc_texture_view(id<MTLTexture> texture, int baseMip, int mips) {
	NSUInteger slices = texture.textureType == MTLTextureTypeCube ? 6 : 1;
	return [texture newTextureViewWithPixelFormat:texture.pixelFormat textureType:texture.textureType
		levels:NSMakeRange(baseMip, mips) slices:NSMakeRange(0, slices)];
}

id<MTLTexture> mc_texture_buffer(Ctx *ctx, id<MTLBuffer> buffer, int format, uint64_t offset, uint64_t length, int texelSize) {
	@autoreleasepool {
		NSUInteger texels = length / texelSize;
		MTLTextureDescriptor *d = [MTLTextureDescriptor textureBufferDescriptorWithPixelFormat:(MTLPixelFormat) format
			width:texels resourceOptions:MTLResourceStorageModeShared usage:MTLTextureUsageShaderRead];
		return [buffer newTextureWithDescriptor:d offset:offset bytesPerRow:texels * texelSize];
	}
}

uint64_t mc_texture_buffer_alignment(Ctx *ctx, int format) {
	return [ctx->device minimumLinearTextureAlignmentForPixelFormat:(MTLPixelFormat) format];
}

id<MTLSamplerState> mc_sampler_new(Ctx *ctx, int addressU, int addressV, int minFilter, int magFilter, int mipFilter, int anisotropy, float maxLod) {
	@autoreleasepool {
		MTLSamplerDescriptor *d = [[MTLSamplerDescriptor new] autorelease];
		d.sAddressMode = (MTLSamplerAddressMode) addressU;
		d.tAddressMode = (MTLSamplerAddressMode) addressV;
		d.minFilter = (MTLSamplerMinMagFilter) minFilter;
		d.magFilter = (MTLSamplerMinMagFilter) magFilter;
		d.mipFilter = (MTLSamplerMipFilter) mipFilter;
		d.maxAnisotropy = anisotropy;
		d.lodMaxClamp = maxLod;
		return [ctx->device newSamplerStateWithDescriptor:d];
	}
}

// ---- pipelines ----

id<MTLLibrary> mc_library_new(Ctx *ctx, const char *source, char *err, int errCap) {
	@autoreleasepool {
		MTLCompileOptions *o = [[MTLCompileOptions new] autorelease];
		o.languageVersion = MTLLanguageVersion3_0;
		o.mathMode = MTLMathModeFast;
		NSError *e = nil;
		id<MTLLibrary> lib = [ctx->device newLibraryWithSource:[NSString stringWithUTF8String:source] options:o error:&e];
		if (!lib) copyError(e, err, errCap);
		return lib;
	}
}

/*
 * desc layout (ints):
 *   [0] vertexBufferCount, then per buffer: bufferIndex, stride, stepRate(0 = per vertex)
 *   [.] attributeCount, then per attribute: location, bufferIndex, offset, vertexFormat
 *   [.] colorCount, then per color: pixelFormat (0 = unused), writeMask, blend, srcRGB, dstRGB, opRGB, srcA, dstA, opA
 *   [.] depthPixelFormat (0 = none)
 *   [.] topologyClass (MTLPrimitiveTopologyClass)
 */
id<MTLRenderPipelineState> mc_pipeline_new(Ctx *ctx, id<MTLLibrary> vlib, const char *vname, id<MTLLibrary> flib, const char *fname,
	const int *desc, char *err, int errCap) {
	@autoreleasepool {
		MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
		pd.vertexFunction = [[vlib newFunctionWithName:[NSString stringWithUTF8String:vname]] autorelease];
		pd.fragmentFunction = [[flib newFunctionWithName:[NSString stringWithUTF8String:fname]] autorelease];
		MTLVertexDescriptor *vd = [MTLVertexDescriptor vertexDescriptor];
		int i = 0;
		int buffers = desc[i++];
		for (int b = 0; b < buffers; b++, i += 3) {
			MTLVertexBufferLayoutDescriptor *l = vd.layouts[desc[i]];
			l.stride = desc[i + 1];
			if (desc[i + 2] > 0) {
				l.stepFunction = MTLVertexStepFunctionPerInstance;
				l.stepRate = desc[i + 2];
			}
		}
		int attributes = desc[i++];
		for (int a = 0; a < attributes; a++, i += 4) {
			MTLVertexAttributeDescriptor *ad = vd.attributes[desc[i]];
			ad.bufferIndex = desc[i + 1];
			ad.offset = desc[i + 2];
			ad.format = (MTLVertexFormat) desc[i + 3];
		}
		if (buffers > 0) pd.vertexDescriptor = vd;
		int colors = desc[i++];
		for (int c = 0; c < colors; c++, i += 9) {
			MTLRenderPipelineColorAttachmentDescriptor *cd = pd.colorAttachments[c];
			cd.pixelFormat = (MTLPixelFormat) desc[i];
			cd.writeMask = (MTLColorWriteMask) desc[i + 1];
			cd.blendingEnabled = desc[i + 2] != 0;
			cd.sourceRGBBlendFactor = (MTLBlendFactor) desc[i + 3];
			cd.destinationRGBBlendFactor = (MTLBlendFactor) desc[i + 4];
			cd.rgbBlendOperation = (MTLBlendOperation) desc[i + 5];
			cd.sourceAlphaBlendFactor = (MTLBlendFactor) desc[i + 6];
			cd.destinationAlphaBlendFactor = (MTLBlendFactor) desc[i + 7];
			cd.alphaBlendOperation = (MTLBlendOperation) desc[i + 8];
		}
		pd.depthAttachmentPixelFormat = (MTLPixelFormat) desc[i++];
		pd.inputPrimitiveTopology = (MTLPrimitiveTopologyClass) desc[i++];
		NSError *e = nil;
		id<MTLRenderPipelineState> pso = [ctx->device newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!pso) copyError(e, err, errCap);
		return pso;
	}
}

id<MTLDepthStencilState> mc_depth_state_new(Ctx *ctx, int compare, int write) {
	@autoreleasepool {
		MTLDepthStencilDescriptor *d = [[MTLDepthStencilDescriptor new] autorelease];
		d.depthCompareFunction = (MTLCompareFunction) compare;
		d.depthWriteEnabled = write != 0;
		if (write) d.label = @"w";  // (mc_r_pipeline marks the open encoder's depth written: mc_tl_restart)
		return [ctx->device newDepthStencilStateWithDescriptor:d];
	}
}

// ---- command encoding ----

static int cpuAhead;  // opt-in (-Dmcopt.cpu.cmdAhead, mc_cpu_flags bit 1)

Enc *mc_enc_new(Ctx *ctx) {
	Enc *enc = calloc(1, sizeof(Enc));
	enc->ctx = ctx;
	return enc;
}

static id<MTLCommandBuffer> cmd(Enc *enc) {
	if (!enc->cmd && enc->cpuNextPending) {  // opt-in (cmdAhead): the buffer made after the last commit
		dispatch_semaphore_wait(enc->cpuNextReady, DISPATCH_TIME_FOREVER);
		enc->cpuNextPending = 0;
		enc->cmd = enc->cpuNext;
		enc->cpuNext = nil;
	}
	if (!enc->cmd) {
		@autoreleasepool {
			enc->cmd = [[enc->ctx->queue commandBuffer] retain];
		}
	}
	return enc->cmd;
}

static void endBlit(Enc *enc) {
	if (enc->blit) {
		[enc->blit endEncoding];
		[enc->blit release];
		enc->blit = nil;
	}
}

#define DEAD_DEPTH (1u << 8)

static void endRender(Enc *enc) {
	if (!enc->render) return;
	for (int i = 0; i < enc->colorCount; i++) {
		// Memoryless attachments have nothing to store.
		if (enc->colors[i]) [enc->render setColorStoreAction:(enc->dead >> i & 1) || enc->colors[i].storageMode == MTLStorageModeMemoryless
			? MTLStoreActionDontCare : MTLStoreActionStore atIndex:i];
	}
	if (enc->depth) [enc->render setDepthStoreAction:(enc->dead & DEAD_DEPTH) ? MTLStoreActionDontCare : MTLStoreActionStore];
	[enc->render endEncoding];
	[enc->render release];
	enc->render = nil;
	enc->dead = 0;
}

// The texture's contents are dead (a full clear is pending); if it's attached to the open encoder, don't store it.
void mc_discard(Enc *enc, id<MTLTexture> texture) {
	if (!enc->render) return;
	for (int i = 0; i < enc->colorCount; i++) {
		if (enc->colors[i] == texture) enc->dead |= 1u << i;
	}
	if (enc->depth == texture) enc->dead |= DEAD_DEPTH;
}

static id<MTLBlitCommandEncoder> blit(Enc *enc) {
	if (!enc->blit) {
		endRender(enc);
		@autoreleasepool {
			enc->blit = [[cmd(enc) blitCommandEncoder] retain];
		}
	}
	return enc->blit;
}

// Our terrain (mcown.m) and the recorder (rec.m) encode compute work between passes: it ends whatever is open and gets the
// frame's command buffer.
id<MTLCommandBuffer> mc_frame_cmd(Enc *enc) {
	endBlit(enc);
	endRender(enc);
	return cmd(enc);
}

// ---- the pre command buffer (terrain culling) ----

void mc_pre_end_encoders(Enc *enc) {
	if (enc->preCompute) {
		[enc->preCompute endEncoding];
		[enc->preCompute release];
		enc->preCompute = nil;
	}
}

id<MTLComputeCommandEncoder> mc_profiled_compute(Enc *enc, id<MTLCommandBuffer> c, MTLDispatchType type) {
	@autoreleasepool {
		return [[c computeCommandEncoderWithDispatchType:type] retain];
	}
}

// A blit encoder on c. Retained: the caller releases it.
id<MTLBlitCommandEncoder> mc_profiled_blit(Enc *enc, id<MTLCommandBuffer> c) {
	@autoreleasepool {
		return [[c blitCommandEncoder] retain];
	}
}

id<MTLCommandBuffer> mc_pre(Enc *enc) {
	if (!enc->pre) {
		@autoreleasepool {
			enc->pre = [[enc->ctx->queue commandBuffer] retain];
		}
	}
	return enc->pre;
}



static void pqSubmit(void);

// Commits everything recorded so far (the pre command buffer first). Returns the retained main command buffer so Java can
// wait on it (frame pacing, fences); it completes after the pre one.
id<MTLCommandBuffer> mc_enc_commit(Enc *enc) {
	mc_res_flush();
	if (enc->pre) {
		mc_pre_end_encoders(enc);
		[enc->pre commit];
		[enc->pre release];
		enc->pre = nil;
	}
	endBlit(enc);
	endRender(enc);
	id<MTLCommandBuffer> c = cmd(enc);
	[c commit];
	enc->cmd = nil;
	if (cpuAhead && !enc->cpuNextPending) {  // opt-in: queue order is commit order, not creation order
		if (!enc->cpuNextReady) enc->cpuNextReady = dispatch_semaphore_create(0);
		enc->cpuNextPending = 1;
		id<MTLCommandQueue> queue = enc->ctx->queue;
		dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INTERACTIVE, 0), ^{
			@autoreleasepool {
				enc->cpuNext = [[queue commandBuffer] retain];
			}
			dispatch_semaphore_signal(enc->cpuNextReady);
		});
	}
	pqSubmit();  // -Dmcopt.metal.presentQueue: the present this frame encoded (nothing without the flag)
	return c;
}

// -Dmcopt.metal.hoistPasses: commits enc's command buffer (the frame's offscreen passes, a second Enc) if it recorded anything. Called right
// before the frame's own commit, so the queue runs it first; the frame's completion implies its.
void mc_enc_commit_side(Enc *enc) {
	endBlit(enc);
	endRender(enc);
	if (!enc->cmd) return;
	mc_res_flush();
	[enc->cmd commit];
	[enc->cmd release];
	enc->cmd = nil;
}

void mc_cmd_wait(id<MTLCommandBuffer> c) { [c waitUntilCompleted]; }
int mc_cmd_done(id<MTLCommandBuffer> c) { return c.status >= MTLCommandBufferStatusCompleted; }
// Nothing recorded since the last commit: no command buffer open (-Dmcopt.cpu.fence).
int mc_enc_empty(Enc *enc) { return enc->cmd == nil && enc->pre == nil; }
// ---- profiling: GPU timestamps at every render encoder's stage boundaries, for one submit at a time ----









void mc_blit_buffer(Enc *enc, id<MTLBuffer> src, uint64_t srcOffset, id<MTLBuffer> dst, uint64_t dstOffset, uint64_t size) {
	[blit(enc) copyFromBuffer:src sourceOffset:srcOffset toBuffer:dst destinationOffset:dstOffset size:size];
}

void mc_blit_buffer_to_texture(Enc *enc, id<MTLBuffer> src, uint64_t offset, int bytesPerRow, int bytesPerImage,
	id<MTLTexture> dst, int slice, int mip, int x, int y, int w, int h) {
	[blit(enc) copyFromBuffer:src sourceOffset:offset sourceBytesPerRow:bytesPerRow sourceBytesPerImage:bytesPerImage
		sourceSize:MTLSizeMake(w, h, 1) toTexture:dst destinationSlice:slice destinationLevel:mip destinationOrigin:MTLOriginMake(x, y, 0)];
}

void mc_blit_texture_to_buffer(Enc *enc, id<MTLTexture> src, int mip, int x, int y, int w, int h,
	id<MTLBuffer> dst, uint64_t offset, int bytesPerRow) {
	[blit(enc) copyFromTexture:src sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(x, y, 0) sourceSize:MTLSizeMake(w, h, 1)
		toBuffer:dst destinationOffset:offset destinationBytesPerRow:bytesPerRow destinationBytesPerImage:(NSUInteger) bytesPerRow * h];
}

void mc_blit_texture_to_texture(Enc *enc, id<MTLTexture> src, id<MTLTexture> dst, int mip, int dx, int dy, int sx, int sy, int w, int h) {
	[blit(enc) copyFromTexture:src sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(sx, sy, 0) sourceSize:MTLSizeMake(w, h, 1)
		toTexture:dst destinationSlice:0 destinationLevel:mip destinationOrigin:MTLOriginMake(dx, dy, 0)];
}

static int foldColorPass;  // -Dmcopt.metal.foldColorPass, set by mc_cpu_flags

static int sameTargets(Enc *enc, int count, id<MTLTexture> const *colors, const float *clears, id<MTLTexture> depth) {
	if (!enc->render || count != enc->colorCount) return 0;
	int same = 1;
	if (depth != enc->depth) {
		// foldColorPass: no depth wanted, one attached: the pass's pipelines have a variant for it (Depth32Float only)
		if (!foldColorPass || depth || !count || enc->depth.pixelFormat != MTLPixelFormatDepth32Float) return 0;
		same = 3;
	}
	for (int i = 0; i < count; i++) {
		if (colors[i] != enc->colors[i] || clears[i * 5] != 0) return 0;
	}
	return same;
}

// opt-in (-Dmcopt.cpu.pass, set by mc_cpu_flags at device creation; off: everything below runs as before).
// bit 0: foldDepthClear finds its pipeline by the attachments' pixel formats in a small table before building the string key
// (the pipeline is the same object: the table only remembers what clearPipelines returned, and clearPipelines never drops an
// entry); mc_render_begin fills one kept MTLRenderPassDescriptor, every field it may hold reset, instead of a new one per pass
// (Metal copies the descriptor when it makes the encoder).
static int cpuPass;

void mc_cpu_flags(int flags) {
	cpuPass = flags & 1;
	cpuAhead = flags >> 1 & 1;
	foldColorPass = flags >> 2 & 1;
}

#define FOLD_SLOTS 16
static struct {
	Ctx *ctx;
	MTLPixelFormat depth;
	int count;
	MTLPixelFormat colors[MAX_COLORS];
	id<MTLRenderPipelineState> pso;  // not retained: owned by ctx->clearPipelines, which keeps every entry
} foldSlots[FOLD_SLOTS];
static int foldUsed;

static id<MTLRenderPipelineState> foldFind(Enc *enc) {
	MTLPixelFormat depth = enc->depth.pixelFormat;
	for (int s = 0; s < foldUsed; s++) {
		if (foldSlots[s].ctx != enc->ctx || foldSlots[s].depth != depth || foldSlots[s].count != enc->colorCount) continue;
		int i = 0;
		for (; i < enc->colorCount; i++) {
			if (foldSlots[s].colors[i] != (enc->colors[i] ? enc->colors[i].pixelFormat : MTLPixelFormatInvalid)) break;
		}
		if (i == enc->colorCount) return foldSlots[s].pso;
	}
	return nil;
}

static void foldKeep(Enc *enc, id<MTLRenderPipelineState> pso) {
	if (!pso || foldUsed == FOLD_SLOTS) return;
	foldSlots[foldUsed].ctx = enc->ctx;
	foldSlots[foldUsed].depth = enc->depth.pixelFormat;
	foldSlots[foldUsed].count = enc->colorCount;
	for (int i = 0; i < enc->colorCount; i++) foldSlots[foldUsed].colors[i] = enc->colors[i] ? enc->colors[i].pixelFormat : MTLPixelFormatInvalid;
	foldSlots[foldUsed].pso = pso;
	foldUsed++;
}

// Clears the open encoder's depth attachment in place with a depth-only full-screen triangle: cheaper than ending the encoder,
// which would store every attachment and load them all back for the next pass.
static void foldDepthClear(Enc *enc, float depthValue, int width, int height) {
	Ctx *ctx = enc->ctx;
	enc->tlDepthWritten = 1;
	@autoreleasepool {
		id<MTLRenderPipelineState> pso = cpuPass ? foldFind(enc) : nil;  // opt-in
		if (!pso) {
		NSMutableString *key = [NSMutableString stringWithFormat:@"fold %lu", (unsigned long) enc->depth.pixelFormat];
		for (int i = 0; i < enc->colorCount; i++) [key appendFormat:@" %lu", (unsigned long) (enc->colors[i] ? enc->colors[i].pixelFormat : 0)];
		pso = ctx->clearPipelines[(id) key];
		if (!pso) {
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[ctx->builtins newFunctionWithName:@"clear_vs"] autorelease];
			for (int i = 0; i < enc->colorCount; i++) {
				if (!enc->colors[i]) continue;
				pd.colorAttachments[i].pixelFormat = enc->colors[i].pixelFormat;
				pd.colorAttachments[i].writeMask = MTLColorWriteMaskNone;
			}
			pd.depthAttachmentPixelFormat = enc->depth.pixelFormat;
			pso = [ctx->device newRenderPipelineStateWithDescriptor:pd error:nil];
			ctx->clearPipelines[(id) key] = pso;
			[pso release];
		}
		if (cpuPass) foldKeep(enc, pso);
		}
		struct { float color[4]; float depth; float pad[3]; } c = {{0}, depthValue, {0}};
		[enc->render setRenderPipelineState:pso];
		[enc->render setDepthStencilState:ctx->depthWrite];
		enc->stKnown = 0;
		[enc->render setCullMode:MTLCullModeNone];
		[enc->render setTriangleFillMode:MTLTriangleFillModeFill];
		[enc->render setDepthBias:0 slopeScale:0 clamp:0];
		[enc->render setViewport:(MTLViewport) {0, 0, width, height, 0, 1}];  // (the last pass may have set its own)
		[enc->render setScissorRect:(MTLScissorRect) {0, 0, width, height}];
		[enc->render setVertexBytes:&c length:sizeof c atIndex:0];
		[enc->render drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
	}
	enc->dead &= ~DEAD_DEPTH;
}

// A render pass whose clear values cover only part of its attachments: clears that rectangle of color 0 (clearColor) and depth
// (depthValue >= 0) with a scissored triangle in the open encoder. Leaves the viewport at the whole attachment.
void mc_r_clear_rect(Enc *enc, int clearColor, float r, float g, float b, float a, float depthValue,
	int x, int y, int w, int h, int width, int height) {
	Ctx *ctx = enc->ctx;
	int clearDepth = enc->depth && depthValue >= 0;
	clearColor = clearColor && enc->colorCount > 0 && enc->colors[0];
	if (!clearColor && !clearDepth) return;
	@autoreleasepool {
		NSMutableString *key = [NSMutableString stringWithFormat:@"rect %d %lu", clearColor, (unsigned long) (enc->depth ? enc->depth.pixelFormat : 0)];
		for (int i = 0; i < enc->colorCount; i++) [key appendFormat:@" %lu", (unsigned long) (enc->colors[i] ? enc->colors[i].pixelFormat : 0)];
		id<MTLRenderPipelineState> pso = ctx->clearPipelines[(id) key];
		if (!pso) {
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[ctx->builtins newFunctionWithName:@"clear_vs"] autorelease];
			if (clearColor) pd.fragmentFunction = [[ctx->builtins newFunctionWithName:@"clear_fs"] autorelease];
			for (int i = 0; i < enc->colorCount; i++) {
				if (!enc->colors[i]) continue;
				pd.colorAttachments[i].pixelFormat = enc->colors[i].pixelFormat;
				pd.colorAttachments[i].writeMask = clearColor && i == 0 ? MTLColorWriteMaskAll : MTLColorWriteMaskNone;
			}
			if (enc->depth) pd.depthAttachmentPixelFormat = enc->depth.pixelFormat;
			NSError *e = nil;
			pso = [ctx->device newRenderPipelineStateWithDescriptor:pd error:&e];
			if (!pso) { NSLog(@"mcopt-metal: clear pipeline: %@", e); return; }
			ctx->clearPipelines[(id) key] = pso;
			[pso release];
		}
		struct { float color[4]; float depth; float pad[3]; } c = {{r, g, b, a}, clearDepth ? depthValue : 0, {0}};
		if (clearDepth) enc->tlDepthWritten = 1;
		[enc->render setRenderPipelineState:pso];
		[enc->render setDepthStencilState:clearDepth ? ctx->depthWrite : ctx->depthKeep];
		enc->stKnown = 0;
		[enc->render setCullMode:MTLCullModeNone];
		[enc->render setTriangleFillMode:MTLTriangleFillModeFill];
		[enc->render setDepthBias:0 slopeScale:0 clamp:0];
		[enc->render setViewport:(MTLViewport) {0, 0, width, height, 0, 1}];
		[enc->render setScissorRect:(MTLScissorRect) {x, y, w, h}];
		[enc->render setVertexBytes:&c length:sizeof c atIndex:0];
		if (clearColor) [enc->render setFragmentBytes:&c length:sizeof c atIndex:0];
		[enc->render drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
	}
}

// Opens `render` on rp at enc's viewport size.
static void openRender(Enc *enc, MTLRenderPassDescriptor *rp) {
	enc->render = [[cmd(enc) renderCommandEncoderWithDescriptor:rp] retain];
	enc->stKnown = 0;
	[enc->render setViewport:(MTLViewport) {0, 0, enc->width, enc->height, 0, 1}];
	[enc->render setFrontFacingWinding:MTLWindingClockwise];  // vertex Y is flipped to keep GL/Vulkan row order, which mirrors winding too
	enc->tlDepthCleared = rp.depthAttachment.texture && rp.depthAttachment.loadAction == MTLLoadActionClear;
	enc->tlDepthClearValue = (float) rp.depthAttachment.clearDepth;
	enc->tlDepthWritten = 0;
}

// mc_tl_restart's attachment guard: 0 when the open render encoder is the standard pass a restart is known to keep exact (every colour a
// memory-backed single-sample 2D texture, depth a memory-backed single-sample Depth32Float, nothing marked dead: a pending discard would
// store don't-care and the reopened encoder would load garbage); else why not: 1 nothing open, 2 no colour, 3 a colour memoryless,
// 4 a colour multisampled or not 2D, 5 no depth, 6 depth not Depth32Float, 7 depth memoryless or multisampled, 8 a pending discard.
// (The backend binds no resolve or stencil attachments.)
int mc_tl_restart_ok(Enc *enc) {
	if (!enc->render) return 1;
	int colours = 0;
	for (int i = 0; i < enc->colorCount; i++) {
		id<MTLTexture> t = enc->colors[i];
		if (!t) continue;
		colours++;
		if (t.storageMode == MTLStorageModeMemoryless) return 3;
		if (t.sampleCount != 1 || t.textureType != MTLTextureType2D) return 4;
	}
	if (!colours) return 2;
	if (!enc->depth) return 5;
	if (enc->depth.pixelFormat != MTLPixelFormatDepth32Float) return 6;
	if (enc->depth.storageMode == MTLStorageModeMemoryless || enc->depth.sampleCount != 1) return 7;
	if (enc->dead) return 8;
	return 0;
}

// mc_tl_restart: the open render encoder ended and reopened on the same attachments, colours loaded back, so the draws before and
// after are passes of their own (a pass's fragments start after all its vertex work; -Dmcopt.own.tl.a1Split splits phase A's first
// part this way). mode 2: when the encoder opened with its depth cleared and nothing in it wrote depth since, the depth still holds
// that clear value: it isn't stored and the new encoder clears it to the same value. Otherwise (mode 1) depth is stored and loaded.
// Returns 0 nothing open, 1 reopened (depth kept), 2 reopened (depth cleared again).
int mc_tl_restart(Enc *enc, int mode) {
	if (!enc->render || mc_tl_restart_ok(enc) != 0) return 0;  // (not a supported pass: the caller's draws stay in this encoder)
	int dead = mode == 2 && enc->depth && enc->tlDepthCleared && !enc->tlDepthWritten;
	float v = enc->tlDepthClearValue;
	if (dead) enc->dead |= DEAD_DEPTH;
	endRender(enc);
	endBlit(enc);
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		for (int i = 0; i < enc->colorCount; i++) {
			if (!enc->colors[i]) continue;
			rp.colorAttachments[i].texture = enc->colors[i];
			rp.colorAttachments[i].loadAction = enc->colors[i].storageMode == MTLStorageModeMemoryless ? MTLLoadActionDontCare : MTLLoadActionLoad;
			rp.colorAttachments[i].storeAction = MTLStoreActionUnknown;
		}
		if (enc->depth) {
			rp.depthAttachment.texture = enc->depth;
			rp.depthAttachment.loadAction = dead ? MTLLoadActionClear : MTLLoadActionLoad;
			rp.depthAttachment.clearDepth = v;
			rp.depthAttachment.storeAction = MTLStoreActionUnknown;
		}
		openRender(enc, rp);
	}
	return 1 + dead;
}

// opt-in (cpuPass): enc's kept pass descriptor with every field mc_render_begin or openRender may have set on it
// before back at its default, except the attachments this pass sets anyway (colors it names, depth when it has one).
static MTLRenderPassDescriptor *keptPass(Enc *enc, int count, id<MTLTexture> const *colors, id<MTLTexture> depth) {
	MTLRenderPassDescriptor *rp = enc->cpuPassDesc;
	if (!rp) rp = enc->cpuPassDesc = [[MTLRenderPassDescriptor alloc] init];
	int was = enc->cpuPassColors;
	for (int i = 0; i < was; i++) {
		if (i < count && colors[i]) continue;
		MTLRenderPassColorAttachmentDescriptor *c = rp.colorAttachments[i];
		c.texture = nil;
		c.loadAction = MTLLoadActionDontCare;
		c.storeAction = MTLStoreActionDontCare;
		c.clearColor = MTLClearColorMake(0, 0, 0, 1);
	}
	enc->cpuPassColors = count;
	if (!depth) {
		MTLRenderPassDepthAttachmentDescriptor *d = rp.depthAttachment;
		d.texture = nil;
		d.loadAction = MTLLoadActionDontCare;
		d.storeAction = MTLStoreActionDontCare;
		d.clearDepth = 1.0;
	}
	rp.renderTargetWidth = 0;
	rp.renderTargetHeight = 0;
	rp.defaultRasterSampleCount = 0;
	return rp;
}

/*
 * Starts a render pass. colors: `count` texture pointers (NULL = unused slot); clears: per color {doClear, r, g, b, a} as floats.
 * Region clears are expressed as a pass that loads, so partial clears go through mc_r_clear_rect.
 * Returns 0 when it opened a new encoder, 1 when the pass continues the open one (same attachments, nothing to clear),
 * 2 when it continues it after clearing depth in place, 3 when it continues it without asking for the depth attached there (foldColorPass).
 */
int mc_render_begin(Enc *enc, int count, id<MTLTexture> const *colors, const float *clears,
	id<MTLTexture> depth, int clearDepth, float depthValue, int width, int height) {
	endBlit(enc);
	int same = sameTargets(enc, count, colors, clears, depth);
	if (same) {
		if (!clearDepth) return same;
		foldDepthClear(enc, depthValue, width, height);
		return 2;
	}
	endRender(enc);
	enc->colorCount = count;
	memcpy(enc->colors, colors, sizeof(id) * count);
	enc->depth = depth;
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = cpuPass ? keptPass(enc, count, colors, depth) : [MTLRenderPassDescriptor renderPassDescriptor];  // opt-in
		for (int i = 0; i < count; i++) {
			if (!colors[i]) continue;
			MTLRenderPassColorAttachmentDescriptor *c = rp.colorAttachments[i];
			c.texture = colors[i];
			const float *cl = clears + i * 5;
			// cl[0]: 0 load, 1 clear, 2 don't care (the pass overwrites every pixel).
			c.loadAction = cl[0] == 2 ? MTLLoadActionDontCare : cl[0] != 0 ? MTLLoadActionClear : MTLLoadActionLoad;
			if (c.loadAction == MTLLoadActionLoad && colors[i].storageMode == MTLStorageModeMemoryless) c.loadAction = MTLLoadActionDontCare;
			c.clearColor = MTLClearColorMake(cl[1], cl[2], cl[3], cl[4]);
			c.storeAction = MTLStoreActionUnknown;  // decided in endRender
		}
		if (depth) {
			rp.depthAttachment.texture = depth;
			rp.depthAttachment.loadAction = clearDepth ? MTLLoadActionClear : MTLLoadActionLoad;
			rp.depthAttachment.clearDepth = depthValue;
			rp.depthAttachment.storeAction = MTLStoreActionUnknown;
		}
		if (count == 0 && !depth) {
			rp.renderTargetWidth = width;
			rp.renderTargetHeight = height;
			rp.defaultRasterSampleCount = 1;
		}
		enc->width = width;
		enc->height = height;
		openRender(enc, rp);
	}
	return 0;
}

// Our terrain's occlusion (mcown.m) only: ends the open render encoder with every live attachment stored and returns a
// concurrent compute encoder (dispatches overlap unless a barrier orders them) for work that reads them; mc_render_resume
// then reopens the pass on the same attachments with their contents loaded back. The reopened encoder has no state but the
// viewport and winding: the caller rebinds the rest.
id<MTLComputeCommandEncoder> mc_render_suspend(Enc *enc) {
	endRender(enc);
	endBlit(enc);
	return mc_profiled_compute(enc, cmd(enc), MTLDispatchTypeConcurrent);
}

void mc_render_resume(Enc *enc, id<MTLComputeCommandEncoder> compute) {
	[compute endEncoding];
	[compute release];
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		for (int i = 0; i < enc->colorCount; i++) {
			if (!enc->colors[i]) continue;
			rp.colorAttachments[i].texture = enc->colors[i];
			rp.colorAttachments[i].loadAction = enc->colors[i].storageMode == MTLStorageModeMemoryless ? MTLLoadActionDontCare : MTLLoadActionLoad;
			rp.colorAttachments[i].storeAction = MTLStoreActionUnknown;
		}
		if (enc->depth) {
			rp.depthAttachment.texture = enc->depth;
			rp.depthAttachment.loadAction = MTLLoadActionLoad;
			rp.depthAttachment.storeAction = MTLStoreActionUnknown;
		}
		openRender(enc, rp);
	}
}

// foldColorPass: the open pass is about to read the depth attached to its encoder: reopen it on the colours alone, contents loaded back.
void mc_render_drop_depth(Enc *enc) {
	if (!enc->render || !enc->depth) return;
	endRender(enc);
	enc->depth = nil;
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		for (int i = 0; i < enc->colorCount; i++) {
			if (!enc->colors[i]) continue;
			rp.colorAttachments[i].texture = enc->colors[i];
			rp.colorAttachments[i].loadAction = MTLLoadActionLoad;
			rp.colorAttachments[i].storeAction = MTLStoreActionUnknown;
		}
		openRender(enc, rp);
	}
}

void mc_r_pipeline(Enc *enc, id<MTLRenderPipelineState> pso, id<MTLDepthStencilState> depth, int cull, int wireframe,
	float biasConstant, float biasSlope, int primitive) {
	id<MTLRenderCommandEncoder> r = enc->render;
	int known = enc->stKnown;
	if (!known || pso != enc->stPso) [r setRenderPipelineState:pso];
	if (depth && (!known || depth != enc->stDepth)) {
		[r setDepthStencilState:depth];
		if (depth.label.length) enc->tlDepthWritten = 1;  // (a writing depth state: mc_depth_state_new labels it)
		enc->stDepth = depth;
	} else if (!known) {
		enc->stDepth = nil;
	}
	if (!known || cull != enc->stCull) [r setCullMode:cull ? MTLCullModeBack : MTLCullModeNone];
	if (!known || wireframe != enc->stWireframe) [r setTriangleFillMode:wireframe ? MTLTriangleFillModeLines : MTLTriangleFillModeFill];
	if (!known || biasConstant != enc->stBiasConstant || biasSlope != enc->stBiasSlope) [r setDepthBias:biasConstant slopeScale:biasSlope clamp:0];
	enc->stPso = pso;
	enc->stCull = cull;
	enc->stWireframe = wireframe;
	enc->stBiasConstant = biasConstant;
	enc->stBiasSlope = biasSlope;
	enc->stKnown = 1;
	enc->primitive = (MTLPrimitiveType) primitive;
}

// index: the slot, and the stages to bind from bit 8 (1 vertex, 2 fragment).
void mc_r_buffer(Enc *enc, int index, id<MTLBuffer> buffer, uint64_t offset) {
	int stages = index >> 8, slot = index & 0xff;
	if (stages & 1) [enc->render setVertexBuffer:buffer offset:offset atIndex:slot];
	if (stages & 2) [enc->render setFragmentBuffer:buffer offset:offset atIndex:slot];
}

void mc_r_vertex_buffer(Enc *enc, int index, id<MTLBuffer> buffer, uint64_t offset) {
	[enc->render setVertexBuffer:buffer offset:offset atIndex:index];
}

void mc_r_bytes(Enc *enc, int index, const void *bytes, int length) {
	// A uniform block's std140 size isn't always a multiple of 16, but the translated MSL struct is (its alignment): bind the
	// struct's size, zero-padded. Every member keeps its bytes; only the struct's tail padding was outside (Metal API validation:
	// "has space for N bytes, but argument has a length(N+4..8)").
	int padded = (length + 15) & ~15;
	uint8_t tmp[4096];
	if (padded != length && padded <= (int) sizeof tmp) {
		memcpy(tmp, bytes, length);
		memset(tmp + length, 0, padded - length);
		bytes = tmp;
		length = padded;
	}
	[enc->render setVertexBytes:bytes length:length atIndex:index];
	[enc->render setFragmentBytes:bytes length:length atIndex:index];
}

void mc_r_texture(Enc *enc, int index, id<MTLTexture> texture, id<MTLSamplerState> sampler) {  // (index: as mc_r_buffer's)
	int stages = index >> 8, slot = index & 0xff;
	if (stages & 1) {
		[enc->render setVertexTexture:texture atIndex:slot];
		if (sampler) [enc->render setVertexSamplerState:sampler atIndex:slot];
	}
	if (stages & 2) {
		[enc->render setFragmentTexture:texture atIndex:slot];
		if (sampler) [enc->render setFragmentSamplerState:sampler atIndex:slot];
	}
}

void mc_r_viewport(Enc *enc, int x, int y, int w, int h) {
	[enc->render setViewport:(MTLViewport) {x, y, w, h, 0, 1}];
}

void mc_r_scissor(Enc *enc, int x, int y, int w, int h) {
	[enc->render setScissorRect:(MTLScissorRect) {x, y, w, h}];
}

void mc_r_index(Enc *enc, id<MTLBuffer> buffer, int intIndices) {
	enc->indexBuffer = buffer;
	enc->indexType = intIndices ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16;
	enc->indexSize = intIndices ? 4 : 2;
}

static void drawFan(Enc *enc, int firstVertex, int vertexCount, int instances, int firstInstance) {
	if (vertexCount < 3) return;
	[enc->render drawIndexedPrimitives:MTLPrimitiveTypeTriangle indexCount:(vertexCount - 2) * 3 indexType:MTLIndexTypeUInt32
		indexBuffer:enc->ctx->fanIndices indexBufferOffset:0 instanceCount:instances baseVertex:firstVertex baseInstance:firstInstance];
}

void mc_r_draw(Enc *enc, int vertexCount, int instances, int firstVertex, int firstInstance) {
	if (vertexCount <= 0) return;
	if (enc->primitive == FAN_PRIMITIVE) {
		drawFan(enc, firstVertex, vertexCount, instances, firstInstance);
		return;
	}
	[enc->render drawPrimitives:enc->primitive vertexStart:firstVertex vertexCount:vertexCount instanceCount:instances baseInstance:firstInstance];
}

void mc_r_draw_indexed(Enc *enc, int indexCount, int instances, int firstIndex, int baseVertex, int firstInstance) {
	if (indexCount <= 0) return;  // (the game issues empty draws; Metal does not allow them)
	// Indexed fans only come with the game's sequential index buffer, so index i is vertex i.
	if (enc->primitive == FAN_PRIMITIVE) {
		drawFan(enc, baseVertex + firstIndex, indexCount, instances, firstInstance);
		return;
	}
	[enc->render drawIndexedPrimitives:enc->primitive indexCount:indexCount indexType:enc->indexType indexBuffer:enc->indexBuffer
		indexBufferOffset:(NSUInteger) firstIndex * enc->indexSize instanceCount:instances baseVertex:baseVertex baseInstance:firstInstance];
}

// params: drawCount × {firstIndex, indexCount, vertexOffset} (VkMultiDrawIndexedInfoEXT layout).
void mc_r_multi_draw_indexed(Enc *enc, const int *params, int drawCount, int instances, int firstInstance) {
	for (int i = 0; i < drawCount; i++, params += 3) {
		[enc->render drawIndexedPrimitives:enc->primitive indexCount:params[1] indexType:enc->indexType indexBuffer:enc->indexBuffer
			indexBufferOffset:(NSUInteger) params[0] * enc->indexSize instanceCount:instances baseVertex:params[2] baseInstance:firstInstance];
	}
}

// GL-style separate arrays: byte offsets into the index buffer, index counts, base vertices.
void mc_r_multi_draw_indexed_separate(Enc *enc, const uint64_t *offsets, const int *counts, const int *baseVertices, int drawCount) {
	for (int i = 0; i < drawCount; i++) {
		[enc->render drawIndexedPrimitives:enc->primitive indexCount:counts[i] indexType:enc->indexType indexBuffer:enc->indexBuffer
			indexBufferOffset:offsets[i] instanceCount:1 baseVertex:baseVertices[i] baseInstance:0];
	}
}

// params: drawCount × {firstVertex, vertexCount} (VkMultiDrawInfoEXT layout).
void mc_r_multi_draw(Enc *enc, const int *params, int drawCount, int instances, int firstInstance) {
	for (int i = 0; i < drawCount; i++, params += 2) {
		[enc->render drawPrimitives:enc->primitive vertexStart:params[0] vertexCount:params[1] instanceCount:instances baseInstance:firstInstance];
	}
}

void mc_r_multi_draw_separate(Enc *enc, const int *firsts, const int *counts, int drawCount) {
	for (int i = 0; i < drawCount; i++) {
		[enc->render drawPrimitives:enc->primitive vertexStart:firsts[i] vertexCount:counts[i]];
	}
}

void mc_r_draw_indexed_indirect(Enc *enc, id<MTLBuffer> buffer, uint64_t offset, int drawCount) {
	for (int i = 0; i < drawCount; i++) {
		[enc->render drawIndexedPrimitives:enc->primitive indexType:enc->indexType indexBuffer:enc->indexBuffer indexBufferOffset:0
			indirectBuffer:buffer indirectBufferOffset:offset + (uint64_t) i * 20];
	}
}

void mc_r_draw_indirect(Enc *enc, id<MTLBuffer> buffer, uint64_t offset, int drawCount) {
	for (int i = 0; i < drawCount; i++) {
		[enc->render drawPrimitives:enc->primitive indirectBuffer:buffer indirectBufferOffset:offset + (uint64_t) i * 16];
	}
}



// Clears part of a color and/or depth texture by drawing a scissored full-screen triangle (Metal can only clear whole attachments).
// depth < 0 leaves the depth texture untouched.
void mc_clear_rect(Enc *enc, id<MTLTexture> color, id<MTLTexture> depthTex, float r, float g, float b, float a, float depth,
	int x, int y, int w, int h, int mip) {
	endBlit(enc);
	endRender(enc);
	Ctx *ctx = enc->ctx;
	@autoreleasepool {
		NSNumber *key = @(((NSUInteger) (color ? color.pixelFormat : 0) << 16) | (depthTex ? depthTex.pixelFormat : 0));
		id<MTLRenderPipelineState> pso = ctx->clearPipelines[key];
		if (!pso) {
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[ctx->builtins newFunctionWithName:@"clear_vs"] autorelease];
			pd.fragmentFunction = color ? [[ctx->builtins newFunctionWithName:@"clear_fs"] autorelease] : nil;
			if (color) pd.colorAttachments[0].pixelFormat = color.pixelFormat;
			if (depthTex) pd.depthAttachmentPixelFormat = depthTex.pixelFormat;
			pso = [ctx->device newRenderPipelineStateWithDescriptor:pd error:nil];
			ctx->clearPipelines[key] = pso;
			[pso release];
		}
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		if (color) {
			rp.colorAttachments[0].texture = color;
			rp.colorAttachments[0].level = mip;
			rp.colorAttachments[0].loadAction = MTLLoadActionLoad;
			rp.colorAttachments[0].storeAction = MTLStoreActionStore;
		}
		if (depthTex) {
			rp.depthAttachment.texture = depthTex;
			rp.depthAttachment.level = mip;
			rp.depthAttachment.loadAction = MTLLoadActionLoad;
			rp.depthAttachment.storeAction = MTLStoreActionStore;
		}
		id<MTLRenderCommandEncoder> re = [cmd(enc) renderCommandEncoderWithDescriptor:rp];
		struct { float color[4]; float depth; float pad[3]; } c = {{r, g, b, a}, depth < 0 ? 0 : depth, {0}};
		[re setRenderPipelineState:pso];
		[re setDepthStencilState:depth >= 0 ? ctx->depthWrite : ctx->depthKeep];
		[re setScissorRect:(MTLScissorRect) {x, y, w, h}];
		[re setVertexBytes:&c length:sizeof c atIndex:0];
		[re setFragmentBytes:&c length:sizeof c atIndex:0];
		[re drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
		[re endEncoding];
	}
}

// ---- surface ----

void mc_layer_configure(Ctx *ctx, CAMetalLayer *layer, int width, int height, int vsync) {
	layer.device = ctx->device;
	layer.pixelFormat = MTLPixelFormatBGRA8Unorm;
	layer.framebufferOnly = YES;
	layer.drawableSize = CGSizeMake(width, height);
	// vsync: bit 0 = display sync; bits 8-15 = maximumDrawableCount (0 = the default, 3; -Dmcopt.metal.drawables)
	layer.displaySyncEnabled = (vsync & 1) != 0;
	int drawables = (vsync >> 8) & 0xff;
	layer.maximumDrawableCount = drawables == 2 || drawables == 3 ? drawables : 3;
}

// ---- present pacing ----
// Minecraft renders far more frames than the display shows, and every present costs the copy pass in mc_present plus
// WindowServer work. Paced, only the last frame that can still make the next refresh is presented; the others render in
// full and are dropped before the copy, as the compositor would have dropped them. The refresh grid comes from a display
// link on the main display (presented handlers report no presentedTime on some displays, the rig's among them). The lead
// is the measured encode-to-GPU-done time of presented frames plus the caller's margin for the compositor's latch.
static _Atomic double nextRefresh, refreshPeriod, gpuLatency;
static double pacedFor, lastPace, frameInterval;

#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations" // CVDisplayLink: its replacement needs a run loop to deliver on
static CVReturn onRefresh(CVDisplayLinkRef link, const CVTimeStamp *now, const CVTimeStamp *next, CVOptionFlags flags, CVOptionFlags *outFlags, void *user) {
	static double hostSeconds;
	if (hostSeconds == 0) {
		mach_timebase_info_data_t tb;
		mach_timebase_info(&tb);
		hostSeconds = (double) tb.numer / tb.denom / 1e9;
	}
	nextRefresh = next->hostTime * hostSeconds; // host time is CACurrentMediaTime's clock
	refreshPeriod = next->videoTimeScale ? (double) next->videoRefreshPeriod / next->videoTimeScale : 0;
	return kCVReturnSuccess;
}

static void startDisplayLink(void) {
	CVDisplayLinkRef link;
	if (CVDisplayLinkCreateWithCGDisplay(CGMainDisplayID(), &link) != kCVReturnSuccess) return;
	CVDisplayLinkSetOutputCallback(link, onRefresh, NULL);
	CVDisplayLinkStart(link); // runs for the life of the process
}
#pragma clang diagnostic pop

static void startDisplayLinkOnce(void) {
	static int started;
	if (started) return;
	started = 1;
	startDisplayLink();
}

// 1 if this frame should be presented: it is the first to make some refresh, and the next one, allowing it twice the
// usual frame interval, would miss it. Frame times jitter, so with one interval of slack the frame after a skip often came
// in late and ~1 refresh in 11 got nothing new (55.6 presents/s at 60 Hz); two give 59.7 at the same fps.
// -Dmcopt.metal.paceAdapt (opt-in): the margin learns the compositor's latch from scanout times. Every paced present registers
// a presented handler with the refresh it was aimed at (paceTarget). If the frame reached the screen more than half a refresh
// after that, it missed the latch (on the laptop's 120 Hz panel such a frame shows a refresh late, or ~1.9 ms after the next
// refresh, right before its successor: the paired presents of LATENCY.md lt4), and the lead grows by PACE_UP; a frame on time
// shrinks it by PACE_DOWN. That settles at about PACE_DOWN / PACE_UP (2%) late frames, just at the latch deadline. Without
// scanout times (presentedTime 0, as on the mini's display) nothing changes: the margin stays the caller's.
static int paceAdapt;
static _Atomic double paceExtra;  // seconds added to the caller's margin
static double paceTarget;         // the refresh the frame being presented was paced for (render thread)
#define PACE_UP 0.00025
#define PACE_DOWN 0.000005
#define PACE_EXTRA_MAX 0.006
static double drawableWait;       // time blocked in nextDrawable since the last mc_pace (render thread)
#define PACE_BLOCKED 0.0005       // a nextDrawable longer than this found every drawable queued or on screen
void mc_pace_adapt(int on) { paceAdapt = on; }
static void paceWatch(id<CAMetalDrawable> drawable) {
	if (!paceAdapt || paceTarget <= 0) return;
	double target = paceTarget, period = refreshPeriod;
	[drawable addPresentedHandler:^(id<MTLDrawable> d) {
		double shown = d.presentedTime;
		if (shown <= 0 || period <= 0) return;
		double e = paceExtra;
		e = shown - target > period * 0.5 ? e + PACE_UP : e - PACE_DOWN;
		paceExtra = e < 0 ? 0 : e > PACE_EXTRA_MAX ? PACE_EXTRA_MAX : e;
	}];
}

int mc_pace(double margin) {
	startDisplayLinkOnce();
	double now = CACurrentMediaTime(), anchor = nextRefresh, period = refreshPeriod, lead = gpuLatency + margin + paceExtra;
	// The interval is the frame's own work: with the drawable wait in it, one blocked frame made the interval look like a whole
	// refresh, so every frame was presented, so every frame blocked: the game stayed at the refresh rate until something broke it.
	if (lastPace > 0) frameInterval += (now - lastPace - drawableWait - frameInterval) * 0.1;
	lastPace = now;
	// Every drawable was taken: sit out one refresh (the queued frame covers it), so the queue drains instead of staying full.
	if (drawableWait > PACE_BLOCKED && period > 0) pacedFor += period;
	drawableWait = 0;
	if (period <= 0 || now - anchor > 0.25) return 1; // no refreshes lately (starting, display asleep): present everything
	double target = anchor + ceil((now + lead - anchor) / period) * period;
	if (target < pacedFor + period / 2 || now + 2 * frameInterval + lead < target) return 0;
	pacedFor = target;
	paceTarget = target;
	return 1;
}

// ---- vsync: read the mouse as late as the frame can still make its refresh ----
// With display sync on the frame rate is the display's, so what is left to choose is when a frame starts. Left to the frame
// limiter's own clock (or to running until nextDrawable blocks) the loop drifts against the refresh: a finished frame waits up
// to a refresh for its turn, and one that got queued behind another stays queued. Here the loop waits before it polls events,
// until the next refresh that has no frame yet, less the time a frame takes from its poll to GPU done, less the caller's margin.
// Idea: HedgehogWSI (MIT, github.com/masterhej/HedgehogWSI), its pacer before input sampling; none of its code is used.
#define VP_N 128
#define VP_RANK 3                    // the lead covers all but this many of the last VP_N frames
// Seconds between two refreshes given up to empty the queue: the first, doubled while that doesn't help (in a window the
// compositor itself shows every frame a refresh later) up to the last.
#define VP_DRAIN 0.5
#define VP_DRAIN_MAX 64.0
static _Atomic double vpTook[VP_N];  // poll to GPU done of the last frames, without waits for a drawable (seconds)
static _Atomic unsigned vpHead;
static _Atomic int vpBehind;         // frames in a row shown a refresh or more after the one they were started for
static _Atomic double vpDrainGap = VP_DRAIN;
static double vpStart, vpTarget, vpDrained;  // render thread: when this frame started, the refresh it is for, the last drain

// Called where a frame's present is encoded: learns from when the frame is finished and when it is shown.
static void vpWatch(id<MTLCommandBuffer> cb, id<CAMetalDrawable> drawable) {
	double start = vpStart, target = vpTarget, period = refreshPeriod, waited = drawableWait;
	if (start <= 0) return;
	vpStart = 0;
	drawableWait = 0;
	[cb addCompletedHandler:^(id<MTLCommandBuffer> b) {
		double took = b.GPUEndTime - start - waited;
		if (took > 0 && took < 0.25) vpTook[vpHead++ % VP_N] = took;
	}];
	[drawable addPresentedHandler:^(id<MTLDrawable> d) {
		double shown = d.presentedTime;
		if (shown <= 0) return;
		if (shown - target > period * 0.5) {
			vpBehind++;
		} else {
			vpBehind = 0;
			vpDrainGap = VP_DRAIN;
		}
	}];
}

static double vpCost(void) {
	double top[VP_RANK + 1] = {0};
	for (int i = 0; i < VP_N; i++) {
		double t = vpTook[i];
		for (int k = 0; k <= VP_RANK; k++) if (t > top[k]) { double x = top[k]; top[k] = t; t = x; }
	}
	return top[VP_RANK];
}

void mc_sleep_precise(int64_t ns);

// Waits; 1 if it paced this frame, 0 if the caller's frame limit has to (limit: frames a second, below the refresh rate; or no
// refreshes lately).
int mc_vsync_wait(int limit, double margin) {
	startDisplayLinkOnce();
	double now = CACurrentMediaTime(), anchor = nextRefresh, period = refreshPeriod;
	if (period <= 0 || now - anchor > 0.25 || limit * period < 0.98) {
		vpStart = 0;
		return 0;
	}
	double cost = vpCost(), lead = cost + margin;
	if (lead > period * 2) lead = period * 2;
	double first = anchor + ceil((now + lead - anchor) / period - 0.001) * period;
	double next = anchor + round((vpTarget + period - anchor) / period) * period;
	// A frame is queued ahead of every new one: leave it one refresh, and the queue is empty again.
	if (vpBehind >= 3 && now - vpDrained > vpDrainGap && cost < period * 1.2) {
		next += period;
		vpDrained = now;
		vpDrainGap = fmin(vpDrainGap * 2, VP_DRAIN_MAX);
		vpBehind = 0;
	}
	double target = next > first && next - first < period * 4 ? next : first;
	mc_sleep_precise((int64_t) ((target - lead - now) * 1e9));
	vpTarget = target;
	vpStart = CACurrentMediaTime();
	return 1;
}

// ---- frame limiter wait ----
// Blocks the calling thread for ns on a kernel timer that may not be deferred: NOTE_CRITICAL with zero leeway. The frame
// limiter's own wait (parkNanos) is a normal-urgency timer, which macOS coalesces by up to a quarter of the wait for the
// render thread's latency tier, so a 60 fps cap ran at 51-57 fps and the limiter spun away the rest of each frame.
void mc_sleep_precise(int64_t ns) {
	static __thread int kq = -1;
	if (ns <= 0) return;
	if (kq < 0) kq = kqueue();
	struct kevent64_s ev, out;
	EV_SET64(&ev, 1, EVFILT_TIMER, EV_ADD | EV_ONESHOT, NOTE_NSECONDS | NOTE_CRITICAL | NOTE_LEEWAY, ns, 0, 0, 0);
	if (kq < 0 || kevent64(kq, &ev, 1, &out, 1, 0, NULL) < 0) {
		struct timespec t = {ns / 1000000000, ns % 1000000000};
		nanosleep(&t, NULL);
	}
}

id<CAMetalDrawable> mc_layer_next(CAMetalLayer *layer) {
	@autoreleasepool {
		double from = CACurrentMediaTime();
		id<CAMetalDrawable> drawable = [[layer nextDrawable] retain];
		drawableWait = CACurrentMediaTime() - from;
		if (drawableWait > PACE_BLOCKED) paceTarget = 0;  // late because it waited, not because the margin was short: paceWatch learns nothing from it
		return drawable;
	}
}

// Draws src into the drawable (flipped back to top-down) and schedules the present on the current command buffer.
void mc_present(Enc *enc, id<CAMetalDrawable> drawable, id<MTLTexture> src) {
	endBlit(enc);
	endRender(enc);
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		rp.colorAttachments[0].texture = drawable.texture;
		rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
		rp.colorAttachments[0].storeAction = MTLStoreActionStore;
		id<MTLRenderCommandEncoder> r = [cmd(enc) renderCommandEncoderWithDescriptor:rp];
		[r setRenderPipelineState:enc->ctx->present];
		[r setFragmentTexture:src atIndex:0];
		[r setFragmentSamplerState:enc->ctx->presentSampler atIndex:0];
		[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
		[r endEncoding];
		double encodedAt = CACurrentMediaTime();
		[cmd(enc) addCompletedHandler:^(id<MTLCommandBuffer> b) { gpuLatency += (CACurrentMediaTime() - encodedAt - gpuLatency) * 0.1; }];
		paceWatch(drawable);
		vpWatch(cmd(enc), drawable);
		[cmd(enc) presentDrawable:drawable];
	}
}

// ---- present off the frame's command buffer (-Dmcopt.metal.presentQueue, vsync off) ----
// Idea: ByteV0rtex, noahdunnagan/mcopt#2. mc_present encodes the drawable's draw and presentDrawable into the frame's own
// command buffer, so the frame's completion, which the render thread waits on (MAX_IN_FLIGHT retire, the uniform ring's
// fences), is tied to the drawable. Here the frame's command buffer only copies the finished image into a staging slot and
// signals pqEvent; once the frame is committed, a command buffer on a second queue waits for that signal, draws the slot into
// the drawable and presents it. Staging slots are fenced: a slot is busy from the frame that fills it until the present
// command buffer that reads it completes (its completed handler clears the flag). If the next slot is still busy, the frame
// skips its present (returns 0) instead of waiting, so the render thread never blocks here and no slot is overwritten while
// it is read. Single caller (the render thread); the handlers only touch atomics.
#define PQ_SLOTS 3
static id<MTLCommandQueue> pqQueue;
static id<MTLEvent> pqEvent;
static uint64_t pqValue;
static id<MTLTexture> pqStaging[PQ_SLOTS];
static _Atomic int pqBusy[PQ_SLOTS];
static int pqNext;
static id<CAMetalDrawable> pqDrawable;  // retained: encoded by mc_present_queued, presented by pqSubmit after the commit
static int pqSlot;
static uint64_t pqWait;
static Ctx *pqCtx;

// Fills the next staging slot with src in the frame's command buffer and signals pqEvent; the slot index, or -1 if that slot
// is still being read by an earlier present (the caller skips this frame's present).
static int pqFill(Enc *enc, id<MTLTexture> src) {
	endBlit(enc);
	endRender(enc);
	Ctx *ctx = pqCtx = enc->ctx;
	int k = pqNext;
	if (atomic_load(&pqBusy[k])) {
		return -1;
	}
	@autoreleasepool {
		if (!pqQueue) {
			pqQueue = [ctx->device newCommandQueue];
			resOnQueue(pqQueue);
			pqEvent = [ctx->device newEvent];
		}
		id<MTLTexture> st = pqStaging[k];
		if (!st || st.width != src.width || st.height != src.height || st.pixelFormat != src.pixelFormat) {
			mc_res_release(st);  // not busy: the present that read it has completed
			MTLTextureDescriptor *d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:src.pixelFormat width:src.width height:src.height mipmapped:NO];
			d.usage = MTLTextureUsageShaderRead;
			d.storageMode = MTLStorageModePrivate;
			st = pqStaging[k] = [ctx->device newTextureWithDescriptor:d];
			mc_res_add(st);
		}
		atomic_store(&pqBusy[k], 1);
		pqNext = (k + 1) % PQ_SLOTS;
		id<MTLBlitCommandEncoder> b = [cmd(enc) blitCommandEncoder];
		[b copyFromTexture:src sourceSlice:0 sourceLevel:0 sourceOrigin:MTLOriginMake(0, 0, 0) sourceSize:MTLSizeMake(src.width, src.height, 1)
			toTexture:st destinationSlice:0 destinationLevel:0 destinationOrigin:MTLOriginMake(0, 0, 0)];
		[b endEncoding];
		[cmd(enc) encodeSignalEvent:pqEvent value:++pqValue];
	}
	return k;
}

// Draws staging slot `slot` into `drawable` on a pqQueue command buffer that first waits for the slot's fill, presents it,
// and frees the slot when the GPU is done with it.
static void pqEncodePresent(id<CAMetalDrawable> drawable, int slot, uint64_t wait, double queuedAt) {
	Ctx *ctx = pqCtx;
	id<MTLCommandBuffer> p = [pqQueue commandBuffer];
	[p encodeWaitForEvent:pqEvent value:wait];
	MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
	rp.colorAttachments[0].texture = drawable.texture;
	rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
	rp.colorAttachments[0].storeAction = MTLStoreActionStore;
	id<MTLRenderCommandEncoder> r = [p renderCommandEncoderWithDescriptor:rp];
	[r setRenderPipelineState:ctx->present];
	[r setFragmentTexture:pqStaging[slot] atIndex:0];
	[r setFragmentSamplerState:ctx->presentSampler atIndex:0];
	[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
	[r endEncoding];
	[p addCompletedHandler:^(id<MTLCommandBuffer> cb) {
		gpuLatency += (CACurrentMediaTime() - queuedAt - gpuLatency) * 0.1;
		atomic_store(&pqBusy[slot], 0);
	}];
	paceWatch(drawable);
	[p presentDrawable:drawable];
	mc_res_flush();
	[p commit];
}

int mc_present_queued(Enc *enc, id<CAMetalDrawable> drawable, id<MTLTexture> src) {
	int k = pqFill(enc, src);
	if (k < 0) return 0;
	if (pqDrawable) {  // a present encoded but not yet submitted (two in one frame): the newer one wins, free the older slot
		[pqDrawable release];
		atomic_store(&pqBusy[pqSlot], 0);
	}
	pqDrawable = [drawable retain];
	pqSlot = k;
	pqWait = pqValue;
	return 1;
}

// -Dmcopt.metal.presentQueue=acquire: the drawable is acquired on the present side too, so the render thread never waits in
// nextDrawable. The frame hands its filled slot to pqWorker (a serial queue at user-interactive QoS) after its commit; the
// worker acquires the drawable, registers the scanout probe and encodes the present. One hand-off is held at a time: a
// newer frame's replaces one the worker hasn't taken yet (the older slot is freed).
static dispatch_queue_t pqWorker;
static _Atomic uint64_t pqHandoff;  // fill value << 2 | slot; 0 = none
static _Atomic int pqScheduled;
static CAMetalLayer *pqLayer;
static double pqQueuedAt[PQ_SLOTS];
static uint64_t pqAcq;  // this frame's hand-off, published by pqSubmit after the commit

int mc_present_queued_acquire(Enc *enc, CAMetalLayer *layer, id<MTLTexture> src) {
	int k = pqFill(enc, src);
	if (k < 0) return 0;
	if (pqAcq) atomic_store(&pqBusy[pqAcq & 3], 0);  // two presents in one frame: the newer one wins
	pqLayer = layer;
	pqQueuedAt[k] = CACurrentMediaTime();
	pqAcq = pqValue << 2 | (uint64_t) k;
	return 1;
}

static void pqWork(void) {
	for (;;) {
		atomic_store(&pqScheduled, 0);
		uint64_t h = atomic_exchange(&pqHandoff, 0);
		if (!h) return;
		int slot = (int) (h & 3);
		@autoreleasepool {
			id<CAMetalDrawable> drawable = [pqLayer nextDrawable];
			if (!drawable) {  // window hidden: drop this present
				atomic_store(&pqBusy[slot], 0);
				continue;
			}
			pqEncodePresent(drawable, slot, h >> 2, pqQueuedAt[slot]);
		}
	}
}

static void pqPublish(void) {
	uint64_t old = atomic_exchange(&pqHandoff, pqAcq);
	pqAcq = 0;
	if (old) {
		atomic_store(&pqBusy[old & 3], 0);
	}
	if (!atomic_exchange(&pqScheduled, 1)) {
		if (!pqWorker) pqWorker = dispatch_queue_create("mcopt.present", dispatch_queue_attr_make_with_qos_class(DISPATCH_QUEUE_SERIAL, QOS_CLASS_USER_INTERACTIVE, 0));
		dispatch_async(pqWorker, ^{ pqWork(); });
	}
}


// After the frame's command buffer is committed: the present command buffer on pqQueue (or the hand-off to pqWorker).
static void pqSubmit(void) {
	if (pqAcq) pqPublish();
	if (!pqDrawable) return;
	@autoreleasepool {
		pqEncodePresent(pqDrawable, pqSlot, pqWait, CACurrentMediaTime());
	}
	[pqDrawable release];
	pqDrawable = nil;
}

