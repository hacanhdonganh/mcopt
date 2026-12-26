package mcopt.metal.mixin.own;

import java.util.List;
import java.util.Map;
import mcopt.metal.own.OwnTerrain;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.own.int.lists=true: vanilla's per-frame section draw lists (LevelRenderer.extractSectionDrawGroups, every visible section x
 * every layer: its draw, then its slice in vanilla's uber buffers) are skipped when vanilla's uber buffers hold no geometry at all,
 * which is the case while our near terrain takes every layer (nothing of ours is ever uploaded there). Exact: with every uber buffer
 * empty, getRenderSectionSlice returns null for every section and layer, so vanilla's walk adds no draw, no section info and no
 * index count; the skip returns the same 0 with the same empty lists. Any vanilla-held layer (improved transparency, a layer outside
 * the compact range, the frame after a toggle) makes a buffer non-empty and the walk runs as before. Checked under vanilla's own
 * lock, as its walk reads the buffers.
 *
 * @relies SectionRenderDispatcher.getRenderSectionSlice: null for a layer whose uber buffer is empty
 */
@Mixin(LevelRenderer.class)
abstract class OwnIntListsMixin {
	@Unique
	private static final String MCOPT$MODE = System.getProperty("mcopt.own.int.lists", "false");
	@Unique
	private static final boolean MCOPT$ON = "true".equals(MCOPT$MODE);

	@Inject(method = "extractSectionDrawGroups", at = @At("HEAD"), cancellable = true)
	private void mcopt$skipVanillaLists(boolean respectTranslucentOrder, List<?> sectionInfos, Map<?, ?> drawGroups, CallbackInfoReturnable<Integer> cir) {
		if (!MCOPT$ON || OwnTerrain.get() == null) return;
		SectionRenderDispatcher d = ((LevelRenderer) (Object) this).sectionRenderDispatcher();
		if (d == null) return;
		d.lock();
		try {
			for (Object buffers : ((OwnIntDispatcherAccess) d).mcopt$uberBuffers().values()) {
				if (!((OwnIntUberAccess) ((OwnIntUberBuffersAccess) buffers).mcopt$vertexBuffer()).mcopt$allocations().isEmpty()) return;
			}
		} finally {
			d.unlock();
		}
		cir.setReturnValue(0);
	}
}
