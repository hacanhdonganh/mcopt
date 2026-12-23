package mcopt.metal.mixin.own;

import mcopt.metal.own.OwnVisible;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.own.int.entityCull=true (needs -Dmcopt.own.int.visible): Sodium's entity culling. An entity that passes vanilla's checks
 * is still skipped when none of the sections its culling box touches (grown by half a block) is in vanilla's visible list, i.e.
 * the occlusion graph found every one of them hidden behind terrain or outside the frustum. As in Sodium, glowing entities, entities
 * that show their name, boxes outside the build height and very large boxes are always kept; so are the camera entity and anything
 * the player rides with.
 */
@Mixin(LevelExtractor.class)
abstract class OwnIntEntityCullMixin {
	@Unique
	private static final boolean MCOPT$ON = Boolean.getBoolean("mcopt.own.int.entityCull") && OwnVisible.ON;
	/** Boxes spanning more sections than this (e.g. the dragon's) are kept without a lookup. */
	@Unique
	private static final int MCOPT$MAX_SECTIONS = 64;

	@Shadow
	@Final
	private Minecraft minecraft;
	@Shadow
	@Final
	private LevelRenderer levelRenderer;
	@Shadow
	private ClientLevel level;

	@Unique
	private final BlockPos.MutableBlockPos mcopt$pos = new BlockPos.MutableBlockPos();

	@Inject(method = "isEntityVisible", at = @At("RETURN"), cancellable = true)
	private void mcopt$entityCull(Entity entity, Frustum frustum, double camX, double camY, double camZ, float partialTick, long fadeMs,
			CallbackInfoReturnable<Boolean> cir) {
		if (!MCOPT$ON || !cir.getReturnValueZ()) return;
		Minecraft mc = this.minecraft;
		if (entity == mc.getCameraEntity() || mc.player != null && (entity.hasIndirectPassenger(mc.player) || mc.player.hasIndirectPassenger(entity))) return;
		if (mc.shouldEntityAppearGlowing(entity) || entity.shouldShowName()) return;
		ViewArea va = this.levelRenderer.viewArea();
		if (va == null || this.level == null) return;
		AABB box = ((OwnIntEntityBoxInvoker) this.levelRenderer.entityRenderDispatcher().getRenderer(entity)).mcopt$cullBox(entity, partialTick);
		if (!Double.isFinite(box.minX + box.minY + box.minZ + box.maxX + box.maxY + box.maxZ)) return;
		if (box.maxY < this.level.getMinY() + 0.5 || box.minY > this.level.getMaxY() - 0.5) return;
		int x0 = SectionPos.posToSectionCoord(box.minX - 0.5), x1 = SectionPos.posToSectionCoord(box.maxX + 0.5);
		int y0 = SectionPos.posToSectionCoord(box.minY - 0.5), y1 = SectionPos.posToSectionCoord(box.maxY + 0.5);
		int z0 = SectionPos.posToSectionCoord(box.minZ - 0.5), z1 = SectionPos.posToSectionCoord(box.maxZ + 0.5);
		if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MCOPT$MAX_SECTIONS) return;
		BlockPos.MutableBlockPos p = this.mcopt$pos;
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				for (int y = y0; y <= y1; y++) {
					SectionRenderDispatcher.RenderSection s = va.getRenderSectionAt(p.set(SectionPos.sectionToBlockCoord(x), SectionPos.sectionToBlockCoord(y), SectionPos.sectionToBlockCoord(z)));
					// a section outside the view area (or the rotating storage's slot for another position): not ours to judge
					if (s == null || s.getSectionNode() != SectionPos.asLong(x, y, z) || OwnVisible.visible(s)) return;
				}
			}
		}
		cir.setReturnValue(false);
	}
}
