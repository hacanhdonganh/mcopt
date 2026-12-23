package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.TintCache;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** -Dmcopt.cpu.tintCache=true: a block's last BlockColors.getTintSources answer (TintCache; one immutable object, safe across threads). */
@Mixin(Block.class)
abstract class TintCacheBlockMixin implements TintCache.Holder {
	@Unique
	private TintCache mcopt$tintCache;

	@Override
	public TintCache mcopt$tintCache() {
		return this.mcopt$tintCache;
	}

	@Override
	public void mcopt$tintCache(TintCache cache) {
		this.mcopt$tintCache = cache;
	}
}
