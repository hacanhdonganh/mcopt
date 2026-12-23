package mcopt.metal.mixin.cpu;

import java.nio.ByteBuffer;
import mcopt.metal.cpu.FastClouds;
import net.minecraft.client.renderer.CloudRenderer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.clouds=true: CloudRenderer.buildMesh's faces written through a pointer (FastClouds; bit-identical). */
@Mixin(CloudRenderer.class)
abstract class CloudMeshMixin {
	@Shadow
	private CloudRenderer.@Nullable TextureData texture;

	@Inject(method = "buildMesh", at = @At("HEAD"), cancellable = true)
	private void mcopt$fastMesh(@Coerce Object relativePos, ByteBuffer faceBuffer, int centerCellX, int centerCellZ, boolean extrude, int radiusCells,
		CallbackInfo ci) {
		CloudRenderer.TextureData texture = this.texture;
		if (texture == null) return;
		if (!FastClouds.build(faceBuffer, relativePos, centerCellX, centerCellZ, extrude, radiusCells, texture.cells(), texture.width(), texture.height())) return;
		ci.cancel();
	}
}
