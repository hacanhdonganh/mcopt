package mcopt.metal;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Uniforms are bound lazily at the next draw, and only when the slot's content actually changed: the frontend re-sends
 * every uniform on each pipeline switch, but Metal's argument slots survive pipeline changes, so most of that is a no-op.
 * Only the stages that read a uniform get it: a texture an earlier pass drew, bound to the vertex stage too, would keep this
 * pass's vertex work waiting for that pass's fragments.
 */
final class MetalRenderPass implements RenderPassBackend {
	private static final int MAX_UNIFORMS = MetalConst.PUSH_CONSTANTS_INDEX;

	private final MetalEncoder encoder;
	/** The native encoder the pass records into (MetalEncoder.passEnc): changes when a hoisted pass goes on in the main one. */
	private long enc;
	private final int areaX, areaY, areaWidth, areaHeight;
	private @Nullable MetalPipeline pipeline;
	private final Object[] pending = new Object[MAX_UNIFORMS];
	private final Object[] bound = new Object[MAX_UNIFORMS];
	/** The stages bound[i] is set in. */
	private final int[] boundStages = new int[MAX_UNIFORMS];
	private int dirtyUpTo;
	/** Metal draw calls issued, multi-draws counted per element, and indices drawn (terrain multi-draws only counted while tracing); for the trace. */
	int draws;
	long indices;
	/** Texel buffers need an MTLTexture view per (buffer, range); build each once per pass. */
	private final Map<GpuBufferSlice, Long> texelViews = new HashMap<>();
	/** What the frontend set in the encoder besides uniforms, put back after our terrain splits the pass (restoreAfterSplit). */
	private long indexHandle;
	private int indexInt;
	private final int[] scissor = new int[4];
	private final @Nullable GpuBufferSlice[] vertexBuffers = new GpuBufferSlice[4];

	private final RenderPassDescriptor descriptor;
	private int subpass;
	private final int[] viewport = new int[4];

	MetalRenderPass(MetalEncoder encoder, RenderPassDescriptor descriptor, int x, int y, int width, int height,
		int targetWidth, int targetHeight, boolean viewportStale) {
		this.encoder = encoder;
		this.enc = encoder.passEnc;
		this.descriptor = descriptor;
		this.areaX = x;
		this.areaY = y;
		this.areaWidth = width;
		this.areaHeight = height;
		// the viewport starts as the whole attachment whatever the render area is (that one only scissors)
		this.viewport[2] = targetWidth;
		this.viewport[3] = targetHeight;
		if (viewportStale) Native.viewport(this.enc, 0, 0, targetWidth, targetHeight);
		this.enableScissor(x, y, width, height);
	}

	@Override
	public void nextSubpass() {
		this.encoder.beginSubpass(this.descriptor, ++this.subpass);
		this.enc = this.encoder.passEnc;
		this.pipeline = null;
		Arrays.fill(this.pending, null);
		this.dirtyUpTo = 0;
		this.restoreAfterSplit();
	}

	@Override
	public void setViewport(int x, int y, int width, int height) {
		this.viewport[0] = x;
		this.viewport[1] = y;
		this.viewport[2] = width;
		this.viewport[3] = height;
		Native.viewport(this.enc, x, y, width, height);
	}

	@Override
	public void pushDebugGroup(Supplier<String> label) {
	}

	@Override
	public void popDebugGroup() {
	}

	@Override
	public void setPipeline(BackendRenderPipeline pipeline) {
		MetalPipeline p = (MetalPipeline) pipeline;
		this.pipeline = p;
		this.applyPipeline(p);
		Arrays.fill(this.pending, 0, p.uniforms.size(), null);
		this.dirtyUpTo = p.uniforms.size();
	}

	private void applyPipeline(MetalPipeline p) {
		boolean foreign = this.encoder.foreignDepth != 0 && p.handleWithDepth != 0;
		Native.pipeline(this.enc, foreign ? p.handleWithDepth : p.handle, foreign ? p.noDepthState : p.depthState, p.cull ? 1 : 0, p.wireframe ? 1 : 0,
			p.depthBiasConstant, p.depthBiasSlope, p.primitive);
	}

	/** foldColorPass: a texture about to be bound is the depth the pass's encoder has attached (sampled, or as an input attachment). */
	private boolean readsForeignDepth() {
		long depth = this.encoder.foreignDepth;
		for (int i = 0; i < this.dirtyUpTo; i++) {
			Object value = this.pending[i];
			if (value instanceof TextureViewAndSampler ts) value = ts.view();
			if (value instanceof MetalTexture.View v && v.metalTexture().handle == depth) return true;
		}
		return false;
	}

	/**
	 * Our terrain encoded its own draw into this pass and left its pipeline state behind: set the
	 * current pipeline's state again (the game's next draw may come without a setPipeline). Its own resources sit in slots no
	 * pipeline here binds, so the uniforms stay as they are.
	 */
	void reapplyPipeline() {
		MetalPipeline p = this.pipeline;
		if (p == null) return;
		this.applyPipeline(p);
	}

	/**
	 * Someone outside the backend split this pass (ended its render encoder and reopened it on the same attachments, as our
	 * own near terrain's occlusion does): the reopened encoder has no state, so everything the frontend set binds again
	 * (uniforms at the next draw, the rest now).
	 */
	void restoreAfterSplit() {
		this.enc = this.encoder.passEnc;
		Arrays.fill(this.bound, null);
		for (int i = this.pending.length - 1; i >= 0; i--) {
			if (this.pending[i] != null) {
				this.dirtyUpTo = Math.max(this.dirtyUpTo, i + 1);
				break;
			}
		}
		Native.viewport(this.enc, this.viewport[0], this.viewport[1], this.viewport[2], this.viewport[3]);
		Native.scissor(this.enc, this.scissor[0], this.scissor[1], this.scissor[2], this.scissor[3]);
		for (int slot = 0; slot < this.vertexBuffers.length; slot++) {
			GpuBufferSlice vb = this.vertexBuffers[slot];
			if (vb != null) Native.vertexBuffer(this.enc, MetalConst.VERTEX_BUFFER_BASE + slot, this.encoder.use(vb.buffer()).handle, vb.offset());
		}
		if (this.indexHandle != 0) Native.index(this.enc, this.indexHandle, this.indexInt);
		if (this.pushed != null) Native.bytes(this.enc, MetalConst.PUSH_CONSTANTS_INDEX, MemoryUtil.memAddress(this.pushed), this.pushed.remaining());
		this.reapplyPipeline();
	}

	@Override
	public void setUniform(int index, @Nullable Object value) {
		this.pending[index] = value;
		this.dirtyUpTo = Math.max(this.dirtyUpTo, index + 1);
	}

	/** The last push constants, for restoreAfterSplit. */
	private @Nullable ByteBuffer pushed;

	@Override
	public void pushConstants(ByteBuffer value) {
		if (this.pushed == null || this.pushed.capacity() < value.remaining()) this.pushed = ByteBuffer.allocateDirect(Math.max(128, value.remaining()));
		this.pushed.clear().put(value.duplicate()).flip();
		Native.bytes(this.enc, MetalConst.PUSH_CONSTANTS_INDEX, MemoryUtil.memAddress(value), value.remaining());
	}

	@Override
	public void enableScissor(int x, int y, int width, int height) {
		Native.scissor(this.enc, x, y, width, height);
		this.scissor[0] = x;
		this.scissor[1] = y;
		this.scissor[2] = width;
		this.scissor[3] = height;
	}

	@Override
	public void disableScissor() {
		this.enableScissor(this.areaX, this.areaY, this.areaWidth, this.areaHeight);
	}

	@Override
	public void setVertexBuffer(int slot, @Nullable GpuBufferSlice vertexBuffer) {
		if (vertexBuffer == null) return;
		if (this.encoder.readsMainWrite(vertexBuffer.buffer())) this.encoder.leaveSide();
		if (MetalConst.VERTEX_BUFFER_BASE + slot > 30) throw new IllegalArgumentException("Metal backend supports vertex buffer slots 0-3, got " + slot);
		Native.vertexBuffer(this.enc, MetalConst.VERTEX_BUFFER_BASE + slot, this.encoder.use(vertexBuffer.buffer()).handle, vertexBuffer.offset());
		this.vertexBuffers[slot] = vertexBuffer;
	}

	@Override
	public void setIndexBuffer(GpuBuffer indexBuffer, IndexType indexType) {
		if (this.encoder.readsMainWrite(indexBuffer)) this.encoder.leaveSide();
		this.indexHandle = this.encoder.use(indexBuffer).handle;
		this.indexInt = indexType == IndexType.INT ? 1 : 0;
		Native.index(this.enc, this.indexHandle, this.indexInt);
	}

	private void bindUniforms(int drawCount) {
		this.draws += drawCount;
		if (this.dirtyUpTo == 0) return;
		if (this.encoder.inSide() && this.readsMainWrites()) this.encoder.leaveSide();
		if (MetalEncoder.LAZY_CLEARS) {
			// a texture still pending its deferred clear is about to be sampled: write the clear first (splits this pass, then everything binds again)
			for (int i = 0; i < this.dirtyUpTo; i++) {
				if (this.pending[i] instanceof TextureViewAndSampler ts && ts.view() instanceof MetalTexture.View v && v.metalTexture().hasPendingClear()) {
					this.encoder.flushClearInPass(v.metalTexture());
				}
			}
		}
		if (this.encoder.foreignDepth != 0 && this.readsForeignDepth()) this.encoder.dropForeignDepth();
		List<CreateInfo.Uniform> uniforms = Objects.requireNonNull(this.pipeline).uniforms;
		for (int i = 0; i < this.dirtyUpTo && i < uniforms.size(); i++) {
			Object value = this.pending[i];
			if (value == null) throw new IllegalStateException("Missing uniform " + uniforms.get(i).name());
			int stages = this.pipeline.stages[i];
			if (value.equals(this.bound[i])) {
				stages &= ~this.boundStages[i];
				this.boundStages[i] |= stages;
			} else {
				this.bound[i] = value;
				this.boundStages[i] = stages;
			}
			if (stages != 0) this.bindUniform(uniforms.get(i), i | stages << 8, value);
		}
		this.dirtyUpTo = 0;
	}

	/** hoistPasses: something about to be bound holds what the frame's own command buffer writes in this submit. */
	private boolean readsMainWrites() {
		for (int i = 0; i < this.dirtyUpTo; i++) {
			Object value = this.pending[i];
			if (value instanceof TextureViewAndSampler ts) value = ts.view();
			if (value instanceof MetalTexture.View v ? this.encoder.readsMainWrite(v.metalTexture())
				: value instanceof GpuBufferSlice slice && this.encoder.readsMainWrite(slice.buffer())) return true;
		}
		return false;
	}

	/** i: the slot, and the stages (MetalPipeline.stages) from bit 8. */
	private void bindUniform(CreateInfo.Uniform uniform, int i, Object value) {
		switch (uniform.type()) {
			case UNIFORM_BUFFER -> {
				GpuBufferSlice slice = (GpuBufferSlice) value;
				Native.buffer(this.enc, i, this.encoder.use(slice.buffer()).handle, slice.offset());
			}
			case COMBINED_IMAGE_SAMPLER -> {
				TextureViewAndSampler ts = (TextureViewAndSampler) value;
				if (!this.encoder.inSide()) ((MetalTexture.View) ts.view()).metalTexture().usedInMain(false);
				Native.texture(this.enc, i, ((MetalTexture.View) ts.view()).handle, ((MetalSampler) ts.sampler()).handle());
			}
			case INPUT_ATTACHMENT -> {
				if (!this.encoder.inSide()) ((MetalTexture.View) value).metalTexture().usedInMain(false);
				Native.texture(this.enc, i, ((MetalTexture.View) value).handle, 0);
			}
			case TEXEL_BUFFER -> {
				GpuBufferSlice slice = (GpuBufferSlice) value;
				var format = Objects.requireNonNull(uniform.gpuFormat());
				long view = TexelViews.ON && TexelViews.active ? TexelViews.get(this.encoder, slice, MetalConst.pixelFormat(format), format.blockSize()) // opt-in
					: this.texelViews.computeIfAbsent(slice, s -> {
					long handle = Native.textureBuffer(this.encoder.ctx, this.encoder.use(s.buffer()).handle, MetalConst.pixelFormat(format), s.offset(),
						s.length(), format.blockSize());
					this.encoder.releaseLater(handle);
					return handle;
				});
				Native.texture(this.enc, i, view, 0);
			}
		}
	}

	@Override
	public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
		this.bindUniforms(1);
		this.indices += (long) indexCount * instanceCount;
		Native.drawIndexed(this.enc, indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
	}

	@Override
	public void multiDrawIndexed(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
		this.bindUniforms(drawCount);
		Native.multiDrawIndexed(this.enc, MemoryUtil.memAddress(drawParameters), drawCount, instanceCount, firstInstance);
	}

	@Override
	public void multiDrawIndexed(PointerBuffer firstIndexOffsets, IntBuffer indexCounts, IntBuffer vertexOffsets, int drawCount) {
		this.bindUniforms(drawCount);
		Native.multiDrawIndexedSeparate(this.enc, MemoryUtil.memAddress(firstIndexOffsets), MemoryUtil.memAddress(indexCounts),
			MemoryUtil.memAddress(vertexOffsets), drawCount);
	}

	@Override
	public void drawIndexedIndirect(GpuBufferSlice commands, int drawCount) {
		if (this.encoder.readsMainWrite(commands.buffer())) this.encoder.leaveSide();
		this.bindUniforms(drawCount);
		Native.drawIndexedIndirect(this.enc, this.encoder.use(commands.buffer()).handle, commands.offset(), drawCount);
	}

	@Override
	public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
		this.bindUniforms(1);
		this.indices += (long) vertexCount * instanceCount;
		Native.draw(this.enc, vertexCount, instanceCount, firstVertex, firstInstance);
	}

	@Override
	public void multiDraw(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
		this.bindUniforms(drawCount);
		Native.multiDraw(this.enc, MemoryUtil.memAddress(drawParameters), drawCount, instanceCount, firstInstance);
	}

	@Override
	public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
		this.bindUniforms(drawCount);
		Native.multiDrawSeparate(this.enc, MemoryUtil.memAddress(firstVertices), MemoryUtil.memAddress(vertexCounts), drawCount);
	}

	@Override
	public void drawIndirect(GpuBufferSlice commands, int drawCount) {
		if (this.encoder.readsMainWrite(commands.buffer())) this.encoder.leaveSide();
		this.bindUniforms(drawCount);
		Native.drawIndirect(this.enc, this.encoder.use(commands.buffer()).handle, commands.offset(), drawCount);
	}

	@Override
	public void writeTimestamp(GpuQueryPool pool, int index) {
	}
}
