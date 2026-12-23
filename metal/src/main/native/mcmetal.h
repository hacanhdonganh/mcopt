// Shared between mcmetal.m (the backend), mcterrain.m (terrain culling) and mcprobe.m (the debug visibility probe).
#import <Metal/Metal.h>

typedef struct {
	id<MTLDevice> device;
	id<MTLCommandQueue> queue;
	id<MTLLibrary> builtins;
	id<MTLRenderPipelineState> present;  // flips the frame into the drawable (same row order as GL/Vulkan)
	id<MTLSamplerState> presentSampler;
	NSMutableDictionary<NSNumber *, id<MTLRenderPipelineState>> *clearPipelines;  // keyed by attachment formats
	id<MTLDepthStencilState> depthWrite, depthKeep;
	id<MTLBuffer> fanIndices;  // {0, k+1, k+2} per triangle: Metal has no fans, so they're drawn as indexed triangle lists
} Ctx;

#define MAX_COLORS 8

typedef struct {
	Ctx *ctx;
	id<MTLCommandBuffer> cmd;
	id<MTLBlitCommandEncoder> blit;
	// Stays open after mc_render_end: if the next pass draws to the same attachments without clearing, it continues in this
	// encoder, which on a tile GPU saves a full store + load of every attachment. Anything else encoded ends it first.
	id<MTLRenderCommandEncoder> render;
	id<MTLTexture> colors[MAX_COLORS];  // attachments of `render`, compared by identity only
	id<MTLTexture> depth;
	int colorCount;
	int width, height;  // of `render`'s viewport
	// Attachments whose contents died while `render` was open (the game cleared them): bit i = color i, bit 8 = depth.
	// Their store actions are decided at endEncoding, so dead ones are never written back to memory.
	unsigned dead;
	id<MTLBuffer> indexBuffer;
	MTLIndexType indexType;
	int indexSize;
	MTLPrimitiveType primitive;
	// Terrain culling only: a command buffer committed right before the frame's `cmd` (neither is enqueued earlier, so the
	// queue runs pre first), so work recorded into it mid-frame (geometry uploads, culling) still runs on the GPU before
	// anything in `cmd`. Opened by the frame's first use (mc_pre), so a frame without any has no second command buffer.
	// Nothing else orders them, on purpose: every buffer of pre's that `cmd` uses is bound or declared with useResource, so
	// hazard tracking orders those accesses, and a queue reports completions in order, so cmd's completion (what fences and
	// frame pacing wait on) implies pre's. An event between them would also wait for all older work on the queue, i.e. the
	// previous frame, and frames would stop overlapping.
	id<MTLCommandBuffer> pre;
	id<MTLComputeCommandEncoder> preCompute;
	// opt-in (-Dmcopt.cpu.pass): mc_render_begin's pass descriptor, kept and reset instead of made per pass; the color
	// attachments it may still name (cpuPassColors).
	MTLRenderPassDescriptor *cpuPassDesc;
	int cpuPassColors;
	// opt-in (-Dmcopt.cpu.cmdAhead): the next frame's command buffer, made on a background queue right after a commit;
	// cmd() takes it (waiting for it if it isn't made yet) instead of making one on the render thread.
	id<MTLCommandBuffer> cpuNext;
	dispatch_semaphore_t cpuNextReady;
	int cpuNextPending;
	// (mc_tl_restart) the open render encoder's depth was cleared at open (to tlDepthClearValue), and
	// whether anything in it wrote depth since (a pipeline whose depth state writes, an in-place depth clear)
	int tlDepthCleared, tlDepthWritten;
	float tlDepthClearValue;
	// What mc_r_pipeline last set in `render` (stKnown 0: unknown, someone else set state or the encoder is new): most pipeline switches
	// change only the pipeline.
	int stKnown, stCull, stWireframe;
	id stPso, stDepth;  // compared by identity only
	float stBiasConstant, stBiasSlope;
} Enc;

id<MTLCommandBuffer> mc_pre(Enc *enc);
// Residency for every resource (-Dmcopt.metal.residencyAll, mcmetal.m): mc_res_add puts a new buffer or texture into the set the
// queues carry; every release of one goes through mc_res_release (the set holds a reference, so a plain release would leak it);
// mc_res_flush commits the set's changes, right before a command buffer commit. All are no-ops while it is off.
void mc_res_add(id<MTLAllocation> allocation);
void mc_res_release(id obj);
void mc_res_flush(void);
// A compute encoder on command buffer c (retained: the caller releases it).
id<MTLComputeCommandEncoder> mc_profiled_compute(Enc *enc, id<MTLCommandBuffer> c, MTLDispatchType type);
id<MTLBlitCommandEncoder> mc_profiled_blit(Enc *enc, id<MTLCommandBuffer> c);
void mc_pre_end_encoders(Enc *enc);
id<MTLComputeCommandEncoder> mc_render_suspend(Enc *enc);
id<MTLCommandBuffer> mc_frame_cmd(Enc *enc);  // the frame's command buffer with no encoder open
void mc_render_resume(Enc *enc, id<MTLComputeCommandEncoder> compute);
