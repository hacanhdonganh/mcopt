package mcopt.metal.cpu;

import java.util.List;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;

/**
 * -Dmcopt.cpu.tintCache=true: Sodium's BlockColors idea (its provider map keyed by block), taken one step further. 26.3's
 * BlockColors.getTintSources looks the block up in an IdentityHashMap (identity hash, probe) for every tinted block the section compiler
 * meshes (vanilla's and mcopt's), every terrain / falling-dust particle and every biome-tinted model. Here each Block keeps the answer it
 * got last, with the BlockColors it came from and that BlockColors' registration count: a hit is a field read and two compares, a
 * register() anywhere makes every block look again. Same lists (vanilla's own lookup fills the cache).
 */
public final class TintCache {
	final BlockColors owner;
	final int generation;
	final List<BlockTintSource> sources;

	TintCache(BlockColors owner, int generation, List<BlockTintSource> sources) {
		this.owner = owner;
		this.generation = generation;
		this.sources = sources;
	}

	/** Block, through TintCacheBlockMixin. */
	public interface Holder {
		TintCache mcopt$tintCache();

		void mcopt$tintCache(TintCache cache);
	}

	/** The cached list, if c was filled by owner at generation. */
	public static List<BlockTintSource> get(TintCache c, BlockColors owner, int generation) {
		return c != null && c.owner == owner && c.generation == generation ? c.sources : null;
	}

	public static TintCache of(BlockColors owner, int generation, List<BlockTintSource> sources) {
		return new TintCache(owner, generation, sources);
	}
}
