package mcopt.metal.mixin.own;

import mcopt.metal.own.OwnTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * -Dmcopt.own.mesh.tStatic / tPlanes (OwnTerrain.TSTATIC, TPLANES): vanilla resorts a nearby section's translucent quads every time the
 * camera steps into another block, and a farther one's when the camera changes side of it. A resort OwnTerrain.resortNeedless
 * calls useless is skipped: no resort task is made, run or uploaded for it.
 */
@Mixin(LevelRenderer.class)
abstract class OwnTStaticMixin {
	@Redirect(method = "scheduleResort", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;resortTransparency()V"))
	private void mcopt$staticTranslucent(SectionRenderDispatcher.RenderSection section) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null) {
			Vec3 cam = Minecraft.getInstance().gameRenderer.mainCamera().position();
			BlockPos o = section.getRenderOrigin();
			if (own.resortNeedless(section.getSectionMesh(), cam.x - o.getX(), cam.y - o.getY(), cam.z - o.getZ())) return;
		}
		section.resortTransparency();
	}
}
