package mcopt.metal.cpu;

import java.util.Arrays;
import mcopt.metal.own.OwnPalette;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;

/**
 * -Dmcopt.cpu.skySources: ChunkSkyLightSources.fillFrom (each column's lowest block with sky light straight from above) for a chunk that
 * just arrived. Vanilla walks the 256 columns one after another, a palette lookup and two block position updates per block, on the render
 * thread; a row of chunks arriving in flight made it the largest part of the slow frames. Here every section is unpacked once and walked
 * layer by layer over the columns still open, and air under air is passed without the occlusion test (it never occludes). Same result.
 *
 * @relies net.minecraft.world.level.lighting.ChunkSkyLightSources.fillFrom: the scan is restated here
 * @relies net.minecraft.world.level.lighting.ChunkSkyLightSources.findLowestSourceY: the scan is restated here
 * @relies net.minecraft.world.level.lighting.ChunkSkyLightSources.isEdgeOccluded: the scan is restated here
 */
public final class SkySources {
	/** Vanilla's test of one block edge: whether `below` keeps the light coming down through `above` out. */
	public interface Edge {
		boolean occluded(BlockState above, BlockState below);
	}

	private static final class Scratch {
		final int[] ids = new int[4096];
		final BlockState[] above = new BlockState[256];
		final short[] open = new short[256];
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private SkySources() {
	}

	/** out[x + z * 16]: vanilla's findLowestSourceY for every column, sections `top` and below; `none` where nothing keeps the light out. */
	public static void find(ChunkAccess chunk, int top, int none, int[] out, Edge edge) {
		Scratch s = SCRATCH.get();
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState[] above = s.above;
		short[] open = s.open;
		int count = 256;
		Arrays.fill(above, air);
		Arrays.fill(out, none);
		for (int i = 0; i < 256; i++) open[i] = (short) i;
		for (int index = top; index >= 0 && count > 0; index--) {
			LevelChunkSection section = chunk.getSection(index);
			if (section.hasOnlyAir()) {
				Arrays.fill(above, air);
				continue;
			}
			int[] ids = s.ids;
			Palette<BlockState> palette = OwnPalette.unpack(section.getStates(), ids);
			int bottom = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index)), lastId = -1;
			BlockState last = null;
			for (int y = 15; y >= 0 && count > 0; y--) {
				int kept = 0;
				for (int k = 0; k < count; k++) {
					int column = open[k], id = ids[y << 8 | column];
					if (id != lastId) {
						last = palette.valueFor(id);
						lastId = id;
					}
					BlockState up = above[column];
					if ((last != air || up != air) && edge.occluded(up, last)) {
						out[column] = bottom + y + 1;
						continue;
					}
					above[column] = last;
					open[kept++] = (short) column;
				}
				count = kept;
			}
		}
		Arrays.fill(above, null);
	}
}
