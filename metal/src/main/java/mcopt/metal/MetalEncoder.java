package mcopt.metal;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import mcopt.metal.cpu.RawMem;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * One MTLCommandBuffer per submit (per frame). Metal tracks hazards on its own, so unlike the Vulkan backend there
 * are no barriers: copies, clears and passes are simply recorded in order.
 */
final class MetalEncoder implements CommandEncoderBackend {
	/** Same pacing as the Vulkan backend: submitting frame N waits for frame N-2. */
	private static final int MAX_IN_FLIGHT = Integer.getInteger("mcopt.metal.inFlight", 2);
	/** Above this, an upload is cheaper as an async GPU blit than as a memcpy on the render thread. */
	private static final long CPU_COPY_MAX = 256 << 10;
	/**
	 * -Dmcopt.metal.presentQueue=true (idea: ByteV0rtex, noahdunnagan/mcopt#2): present from a second command queue, so the frame's
	 * command buffer, which the render thread waits on, never touches the drawable (mc_present_queued in mcmetal.m).
	 */
	static final boolean PRESENT_QUEUE = "true".equals(System.getProperty("mcopt.metal.presentQueue")) || "acquire".equals(System.getProperty("mcopt.metal.presentQueue"));
	/** -Dmcopt.metal.presentQueue=acquire: also acquire the drawable on the present side, so the render thread never waits in nextDrawable. */
	static final boolean PRESENT_ACQUIRE = "acquire".equals(System.getProperty("mcopt.metal.presentQueue"));

	final long ctx;
	final long enc;
	final MetalTransientMemory transientMemory;
	private final ArrayDeque<Frame> inFlight = new ArrayDeque<>();
	private List<Runnable> afterThisFrame = new ArrayList<>();
	private final ArrayList<MetalTexture> pendingClears = new ArrayList<>(8);
	/**
	 * -Dmcopt.metal.lazyClears: a deferred clear is no longer written out as an empty pass whenever some other pass opens (all pending
	 * clears that weren't the new pass's attachments were, in case the pass samples them); it stays pending until the texture is
	 * drawn to (folded into that pass's load action) or actually bound for sampling. The second case splits the open pass: end it, write
	 * the clear, reopen the same attachments with load, restore the pass's state. Why: the game clears the main target, then updates
	 * the lightmap (on ticks) or draws other small passes before the level; the old flush turned the main target's clear into two
	 * full-screen passes, which wait for the previous frame (still drawing that target) and hold up everything after them, so the
	 * level's main pass loses its overlap with the previous frame (~0.6-1 ms of GPU on the base chips on those frames). Exact: every
	 * texture still reads its clear wherever it is read.
	 */
	static final boolean LAZY_CLEARS = Boolean.getBoolean("mcopt.metal.lazyClears");
	/**
	 * -Dmcopt.metal.foldColorPass: a pass without a depth attachment goes on in the open encoder when that one renders to the same colours
	 * and also has a depth attachment. 26.4's GUI passes are colour-only (26.3's had the main depth), so every frame ended the world's
	 * encoder, stored the whole colour target and loaded it again. The pipelines of such passes have a second variant for encoders with
	 * depth, drawn with a depth state that neither tests nor writes. A draw that samples the attached depth splits the pass first.
	 */
	static final boolean FOLD_COLOR_PASS = Boolean.getBoolean("mcopt.metal.foldColorPass");
	/** The open pass has no depth of its own but runs in an encoder with this depth texture attached; 0: it doesn't. */
	long foreignDepth;
	/** The depth attachment of the open encoder as of the last renderBegin. */
	private long encoderDepth;
	private long[] passColors = new long[8];
	private int passColorCount, passWidth, passHeight;
	private long passDepth;
	private boolean passLazy;
	private long submitIndex;
	private long completedIndex = -1;
	private @Nullable MetalRenderPass currentPass;

	private record Frame(long index, long cmd, List<Runnable> after) {
	}

	MetalEncoder(long ctx) {
		this.ctx = ctx;
		this.enc = Native.encNew(ctx);
		this.transientMemory = new MetalTransientMemory(ctx, this);
	}

	/**
	 * -Dmcopt.metal.frameDepthDiscard: at a submit that presented (the frame's end), the main render target's depth is not written back
	 * (its open encoder stores it 'dontCare'). Vanilla clears the main color and depth unconditionally at the start of every frame
	 * (GameRenderer.render: clearColorAndDepthTextures before anything draws) and clears the depth again before the GUI, so nothing
	 * reads the depth a frame ends with: 8 MB a frame at 1080p, 33 MB at 4K of store traffic at the frame's tail.
	 */
	private static final boolean FRAME_DEPTH_DISCARD = Boolean.getBoolean("mcopt.metal.frameDepthDiscard");
	private boolean presentedThisSubmit;

	/** Marks a buffer as referenced by the submit being recorded. Every GPU reference to a buffer must go through here. */
	MetalBuffer use(GpuBuffer buffer) {
		MetalBuffer b = (MetalBuffer) buffer;
		b.lastUse = this.submitIndex;
		return b;
	}

	/** True when no recorded or in-flight GPU work touches b, so the CPU may read and write it right now. */
	private boolean idle(MetalBuffer b) {
		return b.lastUse <= this.completedIndex;
	}

	void releaseLater(long handle) {
		this.afterThisFrame.add(() -> Native.release(handle));
	}

	void afterGpuFinishes(Runnable r) {
		this.afterThisFrame.add(r);
	}

	@Override
	public void submit() {
		if (this.currentPass != null) throw new IllegalStateException("Cannot submit inside a render pass");
		this.transientMemory.endSubmit();
		if (this.presentedThisSubmit && FRAME_DEPTH_DISCARD) {
			net.minecraft.client.renderer.GameRenderer game = net.minecraft.client.Minecraft.getInstance().gameRenderer;
			GpuTexture depth = game != null ? game.mainRenderTarget().getDepthTexture() : null;
			if (depth instanceof MetalTexture t) Native.discard(this.enc, t.handle);  // (no-op unless it is the open encoder's depth)
		}
		this.presentedThisSubmit = false;
		long cmd = Native.encCommit(this.enc);
		this.inFlight.add(new Frame(this.submitIndex++, cmd, this.afterThisFrame));
		this.afterThisFrame = new ArrayList<>();
		while (this.inFlight.size() > MAX_IN_FLIGHT) this.retire(this.inFlight.poll());
	}

	private void retire(Frame frame) {
		Native.cmdWait(frame.cmd);
		frame.after.forEach(Runnable::run);
		Native.release(frame.cmd);
		this.completedIndex = frame.index;
	}

	void waitIdle() {
		while (!this.inFlight.isEmpty()) this.retire(this.inFlight.poll());
	}

	@Override
	public TransientMemory transientMemory() {
		return this.transientMemory;
	}

	@Override
	public RenderPassBackend createRenderPass(RenderPassDescriptor descriptor) {
		this.beginSubpass(descriptor, 0);
		var area = descriptor.renderArea();
		this.currentPass = new MetalRenderPass(this, descriptor, area.x(), area.y(), area.width(), area.height(),
			this.targetWidth, this.targetHeight, this.viewportStale);
		return this.currentPass;
	}

	/** The open pass's attachment size (the viewport a pass starts with, as Vulkan and GL set it), and whether the encoder may hold another. */
	private int targetWidth, targetHeight;
	private boolean viewportStale;

	// Metal encodes successive subpasses as render encoders. A later subpass reads earlier outputs as textures.
	void beginSubpass(RenderPassDescriptor descriptor, int index) {
		var subpass = descriptor.layout().subpass(index);
		var colors = subpass.colorAttachments();
		var attachments = descriptor.attachments();
		int depthIndex = subpass.depthStencilAttachment();
		var depth = depthIndex < 0 ? null : attachments.get(depthIndex);
		// Anything sampled inside this pass must have its deferred clear in memory before the pass starts (with lazyClears: when it's bound)
		boolean lazy = LAZY_CLEARS;
		// Only a few targets are pending. Walk backwards so flushClear can remove
		// the current target without allocating a snapshot for each subpass.
		for (int i = this.pendingClears.size() - 1; i >= 0; i--) {
			MetalTexture t = this.pendingClears.get(i);
			if (t.isDestroyed()) this.pendingClears.remove(i);
			else if (!lazy && !this.isAttachment(t, descriptor, index)) this.flushClear(t);
		}
		var area = descriptor.renderArea();
		int width = area.width(), height = area.height();
		// Clear values apply to the render area only. A load action clears whole attachments, so a smaller area (an item's slot in the
		// GUI item atlas) is cleared by a scissored draw in the open encoder, and passes on the same attachments still share it.
		Vector4fc rectColor = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long colorHandles = stack.nmalloc(8, Math.max(1, colors.size()) * 8);
			long clears = stack.ncalloc(4, Math.max(1, colors.size()) * 5, 4);
			for (int i = 0; i < colors.size(); i++) {
				int slot = colors.getByte(i);
				var attachment = slot < 0 ? null : attachments.get(slot);
				long handle = 0;
				if (attachment != null) {
					MetalTexture.View view = (MetalTexture.View) attachment.textureView();
					handle = view.handle;
					width = view.getWidth(0);
					height = view.getHeight(0);
					Vector4fc clear = attachment.clearValue() != null && firstUse(descriptor, index, slot) ? attachment.clearValue().color() : null;
					if (clear != null && !covers(area, width, height)) {
						if (i == 0) rectColor = clear;
						else this.clearRegion(view.metalTexture(), clear, null, Double.NaN, area.x(), area.y(), area.width(), area.height(), view.baseMipLevel());
						clear = null;
					}
					if (clear == null && view.baseMipLevel() == 0) clear = view.metalTexture().pendingColorClear;
					view.metalTexture().pendingColorClear = null;
					if (clear != null) putClear(clears + i * 20L, clear);
				}
				MemoryUtil.memPutAddress(colorHandles + i * 8L, handle);
			}
			long depthHandle = 0;
			boolean clearDepth = false;
			double depthValue = 0;
			float rectDepth = -1;
			if (depth != null) {
				MetalTexture.View view = (MetalTexture.View) depth.textureView();
				MetalTexture texture = view.metalTexture();
				depthHandle = view.handle;
				if (colors.isEmpty()) {
					width = view.getWidth(0);
					height = view.getHeight(0);
				}
				var explicit = firstUse(descriptor, index, depthIndex) ? depth.clearValue() : null;
				if (explicit != null && !covers(area, width, height)) {
					rectDepth = explicit.depth();
					explicit = null;
				}
				clearDepth = explicit != null || !Double.isNaN(texture.pendingDepthClear);
				if (clearDepth) depthValue = explicit == null ? texture.pendingDepthClear : explicit.depth(); // not NaN in a Load pass's descriptor (Metal API validation)
				texture.pendingDepthClear = Double.NaN;
			}
			this.forgetSettledClears();
			int colorCount = colors.size();
			// (1: the pass goes on in the open encoder, which keeps the last pass's viewport; every other way it is the whole attachment)
			int begun = this.renderBegin(colorCount, colorHandles, clears, depthHandle, clearDepth, (float) depthValue, width, height);
			this.viewportStale = begun == 1 || begun == 3;
			this.targetWidth = width;
			this.targetHeight = height;
			if (rectColor != null || rectDepth >= 0) {
				Vector4fc c = rectColor != null ? rectColor : NO_COLOR;
				Native.passClearRect(this.enc, rectColor != null ? 1 : 0, c.x(), c.y(), c.z(), c.w(), rectDepth, area.x(), area.y(), area.width(), area.height(), width, height);
				this.viewportStale = false;
			}
			this.passLazy = lazy && colorCount <= this.passColors.length;
			if (this.passLazy) {
				for (int i = 0; i < colorCount; i++) this.passColors[i] = MemoryUtil.memGetAddress(colorHandles + i * 8L);
				this.passColorCount = colorCount;
				this.passDepth = depthHandle;
				this.passWidth = width;
				this.passHeight = height;
			}
		}
	}

	/** Native.renderBegin, keeping track of a depth attachment the pass didn't ask for (foldColorPass). */
	private int renderBegin(int count, long colors, long clears, long depth, boolean clearDepth, float depthValue, int width, int height) {
		int begun = Native.renderBegin(this.enc, count, colors, clears, depth, clearDepth ? 1 : 0, depthValue, width, height);
		if (begun == 3) {
			this.foreignDepth = this.encoderDepth;
		} else {
			this.foreignDepth = 0;
			this.encoderDepth = depth;
		}
		return begun;
	}

	/** foldColorPass: the open pass is about to read the depth texture its encoder has attached: go on in an encoder without it. */
	void dropForeignDepth() {
		Native.renderDropDepth(this.enc);
		this.foreignDepth = this.encoderDepth = 0;
		if (this.currentPass != null) this.currentPass.restoreAfterSplit();
	}

	private static final Vector4fc NO_COLOR = new org.joml.Vector4f();

	private static boolean covers(com.mojang.renderpearl.api.commands.RenderPass.RenderArea area, int width, int height) {
		return area.x() <= 0 && area.y() <= 0 && area.x() + area.width() >= width && area.y() + area.height() >= height;
	}

	private static boolean firstUse(RenderPassDescriptor descriptor, int index, int slot) {
		for (int i = 0; i < index; ++i) {
			var previous = descriptor.layout().subpass(i);
			if (previous.depthStencilAttachment() == slot || previous.colorAttachments().contains((byte) slot)) return false;
		}
		return true;
	}

	private boolean isAttachment(MetalTexture t, RenderPassDescriptor descriptor, int index) {
		var subpass = descriptor.layout().subpass(index);
		for (int i = 0; i < subpass.colorAttachments().size(); i++) {
			int slot = subpass.colorAttachments().getByte(i);
			if (slot < 0) continue;
			var view = descriptor.attachments().get(slot).textureView();
			if (view.texture() == t && view.baseMipLevel() == 0) return true;
		}
		int depth = subpass.depthStencilAttachment();
		return depth >= 0 && descriptor.attachments().get(depth).textureView().texture() == t;
	}

	private void forgetSettledClears() {
		for (int i = this.pendingClears.size() - 1; i >= 0; i--) {
			if (!this.pendingClears.get(i).hasPendingClear()) this.pendingClears.remove(i);
		}
	}

	private static void putClear(long at, Vector4fc c) {
		RawMem.putFloat(at, 1);
		RawMem.putFloat(at + 4, c.x());
		RawMem.putFloat(at + 8, c.y());
		RawMem.putFloat(at + 12, c.z());
		RawMem.putFloat(at + 16, c.w());
	}

	@Override
	public void submitRenderPass() {
		if (this.currentPass == null) throw new IllegalStateException("No render pass to submit");
		this.currentPass = null;
	}

	boolean inRenderPass() {
		return this.currentPass != null;
	}

	/** Our terrain: the open pass's pipeline state again after its own draw; false when no pass is open. */
	boolean reapplyPipeline() {
		if (this.currentPass == null) return false;
		this.currentPass.reapplyPipeline();
		return true;
	}

	/** The open pass was split by someone outside the backend (MetalBridge.restorePass); false when no pass is open. */
	boolean restorePass() {
		if (this.currentPass == null) return false;
		this.currentPass.restoreAfterSplit();
		return true;
	}

	/**
	 * lazyClears: t (pending a clear) is about to be sampled inside the open pass: split the pass around writing the clear, then reopen
	 * the pass's attachments with load and restore its state. Without an open pass (or a pass opened the old way) it's flushClear.
	 */
	void flushClearInPass(MetalTexture t) {
		if (!t.hasPendingClear()) return;
		if (this.currentPass == null || !this.passLazy) {
			this.flushClear(t);
			return;
		}
		this.flushClear(t);  // (ends the open render encoder: other attachments)
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long colors = stack.nmalloc(8, Math.max(1, this.passColorCount) * 8);
			long clears = stack.ncalloc(4, Math.max(1, this.passColorCount) * 5, 4);  // all zero: load
			for (int i = 0; i < this.passColorCount; i++) MemoryUtil.memPutAddress(colors + i * 8L, this.passColors[i]);
			this.renderBegin(this.passColorCount, colors, clears, this.passDepth, false, 0, this.passWidth, this.passHeight);
		}
		this.currentPass.restoreAfterSplit();
	}

	/** Writes a deferred clear to memory with an empty pass: needed when the texture is read before it is drawn to. */
	void flushClear(MetalTexture t) {
		if (!t.hasPendingClear()) return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			boolean depthFormat = t.getFormat().hasDepthAspect();
			long colors = stack.nmalloc(8, 8);
			long clears = stack.ncalloc(4, 5, 4);
			MemoryUtil.memPutAddress(colors, depthFormat ? 0 : t.handle);
			if (t.pendingColorClear != null) putClear(clears, t.pendingColorClear);
			boolean clearDepth = !Double.isNaN(t.pendingDepthClear);
			this.renderBegin(depthFormat ? 0 : 1, colors, clears, depthFormat ? t.handle : 0, clearDepth,
				clearDepth ? (float) t.pendingDepthClear : 0, t.getWidth(0), t.getHeight(0));
		}
		t.pendingColorClear = null;
		t.pendingDepthClear = Double.NaN;
		this.pendingClears.remove(t);
	}

	void flushClear(GpuTexture t) {
		this.flushClear((MetalTexture) t);
	}

	private void deferClear(GpuTexture texture, @Nullable Vector4fc color, double depth) {
		MetalTexture t = (MetalTexture) texture;
		if (t.getMipLevels() != 1) {
			// Rare (only mip chains); clear every level for real rather than tracking per-level state.
			for (int mip = 0; mip < t.getMipLevels(); mip++) this.clearRegion(t, color, null, depth, 0, 0, t.getWidth(mip), t.getHeight(mip), mip);
			return;
		}
		if (color != null) t.pendingColorClear = color;
		if (!Double.isNaN(depth)) t.pendingDepthClear = depth;
		if (!this.pendingClears.contains(t)) this.pendingClears.add(t);
		Native.discard(this.enc, t.handle); // old contents are dead: if the open encoder renders to t, skip writing it back
	}

	@Override
	public void clearColorTexture(GpuTexture colorTexture, Vector4fc clearColor) {
		this.deferClear(colorTexture, clearColor, Double.NaN);
	}

	@Override
	public void clearColorAndDepthTextures(GpuTexture colorTexture, Vector4fc clearColor, GpuTexture depthTexture, double clearDepth) {
		this.deferClear(colorTexture, clearColor, Double.NaN);
		this.deferClear(depthTexture, null, clearDepth);
	}

	@Override
	public void clearStencilTexture(GpuTexture texture, byte stencil) {
		throw new UnsupportedOperationException("Metal stencil attachments are unsupported: " + texture.getLabel());
	}

	@Override
	public void clearDepthTexture(GpuTexture depthTexture, double clearDepth) {
		this.deferClear(depthTexture, null, clearDepth);
	}

	private void clearRegion(@Nullable MetalTexture color, @Nullable Vector4fc clearColor, @Nullable MetalTexture depth, double clearDepth,
		int x, int y, int width, int height, int mip) {
		if (color != null) this.flushClear(color);
		if (depth != null) this.flushClear(depth);
		Vector4fc c = clearColor != null ? clearColor : new org.joml.Vector4f();
		Native.clearRect(this.enc, color != null ? color.handle : 0, depth != null ? depth.handle : 0, c.x(), c.y(), c.z(), c.w(),
			Double.isNaN(clearDepth) ? -1 : (float) clearDepth, x, y, width, height, mip);
	}

	@Override
	public void writeToBuffer(GpuBufferSlice destination, ByteBuffer data) {
		MetalBuffer dst = (MetalBuffer) destination.buffer();
		// A blit would end the open render encoder, and wait for every command before it that reads dst. A buffer the GPU isn't
		// using can just be written, it is the same memory; one it is using can move to fresh memory if the write replaces all of it.
		boolean whole = destination.offset() == 0 && data.remaining() == dst.size();
		if (data.remaining() <= CPU_COPY_MAX && (this.idle(dst) || whole && dst.rename())) {
			MemoryUtil.memCopy(MemoryUtil.memAddress(data), dst.address + destination.offset(), data.remaining());
			return;
		}
		GpuBufferSlice staging = this.transientMemory.uploadGpu(data, 1L, GpuBuffer.USAGE_COPY_SRC);
		Native.blitBuffer(this.enc, this.use(staging.buffer()).handle, staging.offset(), this.use(dst).handle, destination.offset(), data.remaining());
	}

	@Override
	public void copyToBuffer(GpuBufferSlice source, GpuBufferSlice target) {
		MetalBuffer src = (MetalBuffer) source.buffer(), dst = (MetalBuffer) target.buffer();
		if (source.length() <= CPU_COPY_MAX && src != dst && this.idle(src) && this.idle(dst)) {
			MemoryUtil.memCopy(src.address + source.offset(), dst.address + target.offset(), source.length());
			return;
		}
		Native.blitBuffer(this.enc, this.use(src).handle, source.offset(), this.use(dst).handle, target.offset(), source.length());
	}

	@Override
	public void writeToTexture(GpuTexture destination, ByteBuffer source, int mip, int layer, int x, int y, int width, int height) {
		this.flushClear(destination);
		GpuBufferSlice staging = this.transientMemory.uploadGpu(source, 16L, GpuBuffer.USAGE_COPY_SRC);
		int bytesPerRow = width * destination.getFormat().blockSize();
		Native.blitBufferToTexture(this.enc, this.use(staging.buffer()).handle, staging.offset(), bytesPerRow, bytesPerRow * height,
			((MetalTexture) destination).handle, layer, mip, x, y, width, height);
	}

	@Override
	public void copyBufferToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth, int sourceHeight, GpuTexture destination,
		int destX, int destY, int copyWidth, int copyHeight, int mip, int layer) {
		this.flushClear(destination);
		int texel = destination.getFormat().blockSize();
		long skip = (sourceX + (long) sourceY * sourceWidth) * texel;
		Native.blitBufferToTexture(this.enc, this.use(source.buffer()).handle, source.offset() + skip, sourceWidth * texel,
			sourceWidth * texel * sourceHeight, ((MetalTexture) destination).handle, layer, mip, destX, destY, copyWidth, copyHeight);
	}

	@Override
	public void copyTextureToBuffer(GpuTexture source, GpuBuffer destination, long offset, int mip, int x, int y, int width, int height) {
		this.flushClear(source);
		Native.blitTextureToBuffer(this.enc, ((MetalTexture) source).handle, mip, x, y, width, height, this.use(destination).handle, offset,
			width * source.getFormat().blockSize());
	}

	@Override
	public void copyTextureToTexture(GpuTexture source, GpuTexture destination, int mip, int destX, int destY, int sourceX, int sourceY, int width, int height) {
		this.flushClear(source);
		this.flushClear(destination);
		Native.blitTextureToTexture(this.enc, ((MetalTexture) source).handle, ((MetalTexture) destination).handle, mip, destX, destY, sourceX, sourceY,
			width, height);
	}

	@Override
	public GpuFence createFence() {
		long current = this.submitIndex;
		// opt-in (-Dmcopt.cpu.fence): a fence made right after submit() with nothing recorded since (vanilla's uniform
		// ring rotates its slot there) covers exactly the work already committed, so it names the last submit instead of the
		// next, still empty one, and the ring's slot is free a frame sooner.
		long index = mcopt.metal.cpu.Cpu.FENCE && current > 0 && Native.encEmpty(this.enc) ? current - 1 : current;
		return new GpuFence() {
			@Override
			public boolean awaitCompletion(long timeoutNs) {
				if (MetalEncoder.this.completedIndex >= index) return true;
				if (index == MetalEncoder.this.submitIndex) {
					if (timeoutNs == 0) return false;
					throw new IllegalStateException("Cannot wait on a fence for the current submit");
				}
				while (MetalEncoder.this.completedIndex < index) {
					Frame oldest = MetalEncoder.this.inFlight.peek();
					if (timeoutNs == 0 && !Native.cmdDone(oldest.cmd)) return false;
					MetalEncoder.this.retire(MetalEncoder.this.inFlight.poll());
				}
				return true;
			}

			@Override
			public void close() {
			}
		};
	}

	@Override
	public void writeTimestamp(GpuQueryPool pool, int index) {
	}

	/** -Dmcopt.metal.presentQueue=acquire: this frame's image goes to a staging slot; the present side acquires the drawable and presents it. */
	void presentAcquire(long layer, GpuTextureView view) {
		this.presentedThisSubmit = true;
		this.flushClear(view.texture());
		Native.presentQueuedAcquire(this.enc, layer, ((MetalTexture.View) view).handle);
	}

	void presentTexture(long drawable, GpuTextureView view) {
		this.presentedThisSubmit = true;
		this.flushClear(view.texture());
		if (PRESENT_QUEUE) {
			// the frame's command buffer only fills a staging slot; the present goes out on a second queue after the commit
			Native.presentQueued(this.enc, drawable, ((MetalTexture.View) view).handle);  // (0: slot still being read, the present skipped)
		} else {
			Native.present(this.enc, drawable, ((MetalTexture.View) view).handle);
		}
	}
}
