package mcopt.metal;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import java.lang.foreign.SymbolLookup;
import org.jspecify.annotations.Nullable;

/**
 * Our own terrain's (mcopt.metal.own) and the debug tools' window into this package: native handles of the backend's objects
 * and the loaded native library, so the backend's own classes stay package-private and its hot paths untouched.
 */
public final class MetalBridge {
	/** Blocks until the GPU has finished every submitted frame (MetalEncoder.waitIdle): own's level-change release (OwnTerrain.disposeAll). */
	public static void waitIdle(Object encoder) {
		((MetalEncoder) encoder).waitIdle();
	}

	private MetalBridge() {
	}

	/** libmcmetal as loaded by the backend. */
	public static SymbolLookup library() {
		return Native.lookup();
	}

	public static long newBuffer(long ctx, long size) {
		return Native.bufferNew(ctx, size);
	}

	public static long bufferContents(long buffer) {
		return Native.bufferContents(buffer);
	}

	/** Copies w x h texels at (x, y) of texture (mip 0) into buffer at offset, at the frame's current point (a blit). */
	public static void readTextureRegion(long enc, long texture, int x, int y, int w, int h, int bytesPerPixel, long buffer, long offset) {
		Native.blitTextureToBuffer(enc, texture, 0, x, y, w, h, buffer, offset, w * bytesPerPixel);
	}

	public static long textureHandle(GpuTexture texture) {
		((MetalTexture) texture).usedInMain(true);  // (what the caller does with it isn't tracked)
		return ((MetalTexture) texture).handle;
	}

	/** Whether the texture was created with ShaderWrite usage (a compute kernel may write it). */
	public static boolean shaderWritable(GpuTexture texture) {
		return texture instanceof MetalTexture t && t.shaderWrite;
	}

	public static long viewHandle(GpuTextureView view) {
		((MetalTexture.View) view).metalTexture().usedInMain(false);
		return ((MetalTexture.View) view).handle;
	}

	public static long samplerHandle(GpuSampler sampler) {
		return ((MetalSampler) sampler).handle();
	}

	/**
	 * mc_sampler_new's arguments for sampler, as MetalSampler.create computed them: {addressU, addressV, min, mag, mip, anisotropy,
	 * maxLod} (the own renderer's frame capture, -Dmcopt.own.capture, records them for its replay).
	 */
	public static float[] samplerParams(GpuSampler sampler) {
		MetalSampler s = (MetalSampler) sampler;
		double lod = s.getMaxLod().orElse(1000.0);
		return new float[] {MetalConst.addressMode(s.getAddressModeU()), MetalConst.addressMode(s.getAddressModeV()), MetalConst.filter(s.getMinFilter()),
			MetalConst.filter(s.getMagFilter()), lod > 0.25 ? 2 : 0, Math.max(1, s.getMaxAnisotropy()), (float) Math.max(0.25, lod)};
	}

	/** The backend's encoder behind a frontend command encoder, or null when the game isn't on the Metal backend. */
	public static @Nullable Object encoder(CommandEncoderBackend backend) {
		return backend instanceof MetalEncoder e ? e : null;
	}

	/**
	 * Native handle of buffer, marked as used by the frame being recorded (so the backend won't rewrite it in place while
	 * the GPU may still read it): for drawing with the game's own uniform buffers (mcopt.metal.own).
	 */
	public static long useBuffer(Object encoder, GpuBuffer buffer) {
		return ((MetalEncoder) encoder).use(buffer).handle;
	}

	/** buffer's memory if the CPU may write it now (ours, and no command recorded or running uses it), else 0. */
	public static long idleAddress(GpuBuffer buffer) {
		return buffer instanceof MetalBuffer b ? b.idleAddress() : 0;
	}

	/** CPU address of buffer's current memory (0 for GPU-only storage), for reading what the CPU last wrote into it. */
	public static long bufferAddress(GpuBuffer buffer) {
		return ((MetalBuffer) buffer).address;
	}

	/** Native Enc* of encoder (the object encoder() returned). */
	public static long enc(Object encoder) {
		return ((MetalEncoder) encoder).enc;
	}

	public static long ctx(Object encoder) {
		return ((MetalEncoder) encoder).ctx;
	}

	/** A pending (deferred) clear of texture written to memory now, for reading it outside a render pass. */
	public static void flushClear(Object encoder, GpuTexture texture) {
		((MetalEncoder) encoder).flushClear(texture);
	}

	/**
	 * Our terrain drew into the open render pass with its own pipeline: put the pass's current
	 * pipeline state back. False when no pass is open (nothing was drawn into one).
	 */
	public static boolean reapplyPipeline(Object encoder) {
		return ((MetalEncoder) encoder).reapplyPipeline();
	}

	/**
	 * The open render pass was split (its render encoder ended and reopened on the same attachments, mc_render_suspend /
	 * mc_render_resume): bind all of the pass's state again. False when no pass is open.
	 */
	public static boolean restorePass(Object encoder) {
		return ((MetalEncoder) encoder).restorePass();
	}

	/** Whether a render pass is open on encoder, and then in the frame's main command buffer (our terrain draws only into one). */
	public static boolean inRenderPass(Object encoder) {
		MetalEncoder e = (MetalEncoder) encoder;
		if (!e.inRenderPass()) return false;
		e.leaveSide();
		return true;
	}

}
