package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.SkySources;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.skySources (SkySources): the scan of a whole chunk; single block updates stay vanilla's. */
@Mixin(ChunkSkyLightSources.class)
abstract class SkySourcesMixin {
	@Shadow
	@Final
	private int minY;
	@Shadow
	@Final
	private BitStorage heightmap;

	@Shadow
	private static boolean isEdgeOccluded(BlockState above, BlockState below) {
		throw new AssertionError();
	}

	@Inject(method = "fillFrom", at = @At("HEAD"), cancellable = true)
	private void mcopt$fill(ChunkAccess chunk, CallbackInfo ci) {
		int top = chunk.getHighestFilledSectionIndex();
		if (top == -1) return;
		int[] lowest = new int[256];
		SkySources.find(chunk, top, this.minY, lowest, SkySourcesMixin::isEdgeOccluded);
		for (int i = 0; i < 256; i++) this.heightmap.set(i, Math.max(lowest[i], this.minY) - this.minY);
		ci.cancel();
	}
}
