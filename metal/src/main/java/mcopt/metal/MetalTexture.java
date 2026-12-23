package mcopt.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.common.BaseGpuTexture;
import com.mojang.renderpearl.backend.common.BaseGpuTextureView;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

class MetalTexture extends BaseGpuTexture {
	final long handle;
	/** The encoder log: the submit this texture was last bound in (cold binds: not in the last 30). */
	long encLastBind = -1000;
	/** -Dmcopt.metal.residentAnim: in the animation frames' residency set (removed before release), and its bytes. */
	boolean resident;
	long residentBytes;
	/** Created with ShaderWrite usage (a compute kernel may write it). */
	boolean shaderWrite;
	/** The last submit whose main command buffer used this texture at all, and wrote it (MetalEncoder.HOIST_PASSES). */
	long mainUse = -1, mainWrite = -1;
	private final MetalEncoder encoder;
	private boolean closed;
	/** Open views. A closed texture lives on until its last view closes (26.4's UiLightmap and OverlayTexture keep only the view). */
	private int views;

	/**
	 * A clear that hasn't touched memory yet. Tile GPUs pay a full framebuffer write for a standalone clear and another
	 * read when the next pass loads it; folding the clear into the next pass's load action costs nothing.
	 */
	@Nullable Vector4fc pendingColorClear;
	double pendingDepthClear = Double.NaN;

	MetalTexture(MetalEncoder encoder, long handle, @GpuTexture.Usage int usage, String label, GpuFormat format, int width, int height, int layers, int mips) {
		super(usage, label, format, width, height, layers, mips);
		this.encoder = encoder;
		this.handle = handle;
	}

	/** The main command buffer reads (write: or writes) this texture in the submit being recorded. */
	void usedInMain(boolean write) {
		this.mainUse = this.encoder.submitIndex();
		if (write) this.mainWrite = this.mainUse;
	}

	boolean hasPendingClear() {
		return this.pendingColorClear != null || !Double.isNaN(this.pendingDepthClear);
	}

	@Override
	public boolean isClosed() {
		return this.closed;
	}

	@Override
	public void close() {
		if (!this.closed) {
			this.closed = true;
			if (this.views == 0) this.destroy();
		}
	}

	/** Closed with no view left: nothing can use it any more (isClosed alone still allows drawing through a view). */
	boolean isDestroyed() {
		return this.closed && this.views == 0;
	}

	private void removeView() {
		if (--this.views == 0 && this.closed) this.destroy();
	}

	private void destroy() {
		if (this.resident) {
			Native.textureResident(this.encoder.ctx, this.handle, 0);
			MetalDevice.residentReleased(this);
		}
		this.encoder.releaseLater(this.handle);
	}

	static final class View extends BaseGpuTextureView {
		final long handle;
		private final boolean ownsHandle;
		private final MetalEncoder encoder;
		private boolean closed;

		View(MetalEncoder encoder, MetalTexture texture, int baseMip, int mips) {
			super(texture, baseMip, mips);
			this.encoder = encoder;
			// A view of the whole texture is the texture itself; only sub-ranges need a real MTLTexture view.
			this.ownsHandle = baseMip != 0 || mips != texture.getMipLevels();
			this.handle = this.ownsHandle ? Native.textureView(texture.handle, baseMip, mips) : texture.handle;
			texture.views++;
		}

		MetalTexture metalTexture() {
			return (MetalTexture) this.texture();
		}

		@Override
		public boolean isClosed() {
			return this.closed;
		}

		@Override
		public void close() {
			if (!this.closed) {
				this.closed = true;
				if (this.ownsHandle) this.encoder.releaseLater(this.handle);
				this.metalTexture().removeView();
			}
		}
	}

	static MetalTexture of(GpuTextureView view) {
		return (MetalTexture) view.texture();
	}
}
