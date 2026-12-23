package mcopt.metal.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.Lightmap;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.metal.lightmapDouble: the lightmap in a ring of copies. Vanilla rewrites its one 16x16 lightmap on every tick (the torch
 * flicker term changes each tick), and the terrain samples it in the vertex stage. Each update draws into the copy no frame still on
 * the GPU reads and then makes it current. Up to mcopt.metal.inFlight frames (2) can be on the GPU besides the one being recorded,
 * so the ring holds inFlight + 1 copies: with only two, frame N rewrote the copy frame N-2 could still be reading, and torch light
 * flickered at dusk and at night, when block light shows. Exact: the update is a full-screen triangle without blending whose output
 * depends only on its uniforms, so every texel is rewritten, and getTextureView() hands out the one last written. 1 KB a copy.
 */
@Mixin(Lightmap.class)
public class LightmapDoubleMixin {
	@Unique
	private static final boolean MCOPT_ON = Boolean.getBoolean("mcopt.metal.lightmapDouble");
	@Unique
	private static final int MCOPT_COPIES = Math.max(2, Integer.getInteger("mcopt.metal.inFlight", 2) + 1);

	@Shadow
	@Final
	private GpuTextureView textureView;

	@Shadow
	@Final
	private static Vector4fc CLEAR_COLOR;

	/** The ring: [0] is vanilla's own texture, the rest made on first use. */
	@Unique
	private GpuTexture[] mcopt$textures;
	@Unique
	private GpuTextureView[] mcopt$views;
	@Unique
	private int mcopt$current;
	@Unique
	private boolean mcopt$drew;

	@Redirect(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/Lightmap;textureView:Lcom/mojang/renderpearl/api/textures/GpuTextureView;"))
	private GpuTextureView mcopt$target(Lightmap self) {
		if (!MCOPT_ON) return this.textureView;
		if (this.mcopt$views == null) {
			GpuDevice device = RenderSystem.getDevice();
			this.mcopt$textures = new GpuTexture[MCOPT_COPIES];
			this.mcopt$views = new GpuTextureView[MCOPT_COPIES];
			this.mcopt$views[0] = this.textureView;
			for (int i = 1; i < MCOPT_COPIES; i++) {
				this.mcopt$textures[i] = device.createTexture("Lightmap " + (i + 1), 13, GpuFormat.RGBA8_UNORM, 16, 16, 1, 1);
				this.mcopt$views[i] = device.createTextureView(this.mcopt$textures[i]);
				device.createCommandEncoder().clearColorTexture(this.mcopt$textures[i], CLEAR_COLOR);
			}
		}
		this.mcopt$drew = true;
		return this.mcopt$views[(this.mcopt$current + 1) % MCOPT_COPIES];  // the oldest: no frame in flight reads it
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void mcopt$swap(CallbackInfo ci) {
		if (this.mcopt$drew) this.mcopt$current = (this.mcopt$current + 1) % MCOPT_COPIES;
		this.mcopt$drew = false;
	}

	@Inject(method = "getTextureView", at = @At("HEAD"), cancellable = true)
	private void mcopt$current(CallbackInfoReturnable<GpuTextureView> cir) {
		if (MCOPT_ON && this.mcopt$views != null) cir.setReturnValue(this.mcopt$views[this.mcopt$current]);
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void mcopt$close(CallbackInfo ci) {
		if (this.mcopt$views == null) return;
		for (int i = 1; i < MCOPT_COPIES; i++) {
			this.mcopt$views[i].close();
			this.mcopt$textures[i].close();
		}
	}
}
