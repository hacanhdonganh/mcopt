package mcopt.metal.mixin.cpu;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.blockEntityCull=true: Sodium's block-entity frustum test. 26.3 extracts every block entity of every visible section
 * that is near enough (BlockEntityRenderer.shouldRender), building its render state and submitting it, whether or not it is on
 * screen: a visible section is one that touches the (camera-cube-widened) frustum, not each of its block entities. Here a section's
 * block entity whose box, widened by MARGIN, lies outside the camera's cull frustum gets no render state (tryExtractRenderState
 * returns null, as for one too far away). Only on the section path (offScreen false: its renderer doesn't draw outside its block);
 * the globally rendered ones (beacon beams, end gateways, structure blocks) stay vanilla's.
 *
 * <p>Same picture for vanilla's block entities: none draws more than a block outside its own (standing banners reach one block up,
 * wall banners one down, a bed's foot and a moving piston one aside). A mod's renderer that draws farther and doesn't say
 * shouldRenderOffScreen could vanish at the screen's edge: mcopt.cpu.blockEntityCull=false turns this off.
 */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityCullMixin {
	private static final double MARGIN = 1.0;

	@Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
	private void mcopt$frustum(BlockEntity blockEntity, float partialTicks, ModelFeatureRenderer.@Nullable CrumblingOverlay breakProgress, boolean offScreen,
		CallbackInfoReturnable<BlockEntityRenderState> cir) {
		if (offScreen) return;
		BlockPos p = blockEntity.getBlockPos();
		int x = p.getX(), y = p.getY(), z = p.getZ();
		int r = ((BlockEntityCullFrustumAccess) Minecraft.getInstance().gameRenderer.mainCamera().getCullFrustum())
			.mcopt$cubeInFrustum(x - MARGIN, y - MARGIN, z - MARGIN, x + 1 + MARGIN, y + 1 + MARGIN, z + 1 + MARGIN);
		if (r != -2 && r != -1) cir.setReturnValue(null);  // (Frustum.isVisible: INSIDE or INTERSECT)
	}
}
