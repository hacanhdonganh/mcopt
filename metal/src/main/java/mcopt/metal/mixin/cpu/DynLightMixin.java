package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Collection;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.dynLight=true: LambDynamicLights asks its table about the 27 cells around a block for every particle and entity of every
 * frame, and the table only changes once a tick. Whether those 27 cells hold any light source at all is the same for a whole 8-block
 * cell, so it is remembered until the table is built again: with none, the answer is 0, the one its own loop would give. A cell with
 * sources near it takes its own path (a source may move between two builds). Render thread only; the meshers ask as before.
 */
@Mixin(targets = "dev.lambdaurora.lambdynlights.engine.DynamicLightingEngine", remap = false)
abstract class DynLightMixin {
	@Unique private static final int MCOPT$SIZE = 1024;
	@Unique private final long[] mcopt$cell = new long[MCOPT$SIZE];
	/** The build an entry is from, times two, plus one if the cells hold a source. */
	@Unique private final int[] mcopt$state = new int[MCOPT$SIZE];
	@Unique private int mcopt$build = 1;

	@Shadow public abstract boolean hasEntriesAt(int x, int y, int z);

	// (after its check that dynamic lights are on)
	@Inject(method = "getDynamicLightLevel", at = @At(value = "NEW", target = "net/minecraft/core/BlockPos$MutableBlockPos"), cancellable = true, require = 0)
	private void mcopt$none(BlockPos pos, CallbackInfoReturnable<Double> cir) {
		if (!RenderSystem.isOnRenderThread()) return;
		int x = pos.getX() >> 3, y = pos.getY() >> 3, z = pos.getZ() >> 3;
		long cell = BlockPos.asLong(x, y, z);
		int i = (x * 31 + y) * 31 + z & MCOPT$SIZE - 1, empty = this.mcopt$build << 1;
		if (this.mcopt$cell[i] != cell || (this.mcopt$state[i] & ~1) != empty) {
			this.mcopt$cell[i] = cell;
			this.mcopt$state[i] = empty | (this.mcopt$near(x, y, z) ? 1 : 0);
		}
		if (this.mcopt$state[i] == empty) cir.setReturnValue(0.0);
	}

	@Unique
	private boolean mcopt$near(int x, int y, int z) {
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -1; dz <= 1; dz++) if (this.hasEntriesAt(x + dx, y + dy, z + dz)) return true;
			}
		}
		return false;
	}

	@Inject(method = "computeSpatialLookup", at = @At("RETURN"), require = 1)
	private void mcopt$built(Collection<?> sources, CallbackInfo ci) {
		this.mcopt$build++;
	}

	@Inject(method = "resize", at = @At("RETURN"), require = 1)
	private void mcopt$resized(int size, CallbackInfo ci) {
		this.mcopt$build++;
	}
}
