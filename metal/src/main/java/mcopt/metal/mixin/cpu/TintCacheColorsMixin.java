package mcopt.metal.mixin.cpu;

import java.util.List;
import java.util.Map;
import mcopt.metal.cpu.TintCache;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.tintCache=true: BlockColors.getTintSources through the block's own cache (TintCache). An overwrite rather than a cancelling
 * inject: the call is meant to cost a field read, not a CallbackInfoReturnable (no mod tested hooks it; Fabric registers through
 * register(), which bumps the count).
 */
@Mixin(BlockColors.class)
abstract class TintCacheColorsMixin {
	@Shadow @Final private Map<Block, List<BlockTintSource>> sources;

	/** register() calls so far (volatile: a mod registering later reaches the meshing threads). */
	@Unique
	private volatile int mcopt$generation;

	@Inject(method = "register", at = @At("TAIL"))
	private void mcopt$registered(List<BlockTintSource> layers, Block[] blocks, CallbackInfo ci) {
		this.mcopt$generation++;
	}

	/**
	 * @author mcopt
	 * @reason vanilla's lookup kept per block (TintCache)
	 */
	@Overwrite
	public List<BlockTintSource> getTintSources(BlockState state) {
		Block block = state.getBlock();
		TintCache.Holder holder = (TintCache.Holder) block;
		BlockColors self = (BlockColors) (Object) this;
		int generation = this.mcopt$generation;
		List<BlockTintSource> cached = TintCache.get(holder.mcopt$tintCache(), self, generation);
		if (cached != null) return cached;
		List<BlockTintSource> found = this.sources.getOrDefault(block, List.of());
		holder.mcopt$tintCache(TintCache.of(self, generation, found));
		return found;
	}
}
