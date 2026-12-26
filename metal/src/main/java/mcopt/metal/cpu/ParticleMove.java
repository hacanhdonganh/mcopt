package mcopt.metal.cpu;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * -Dmcopt.cpu.particleMove=true: whether a moving particle has nothing at all to collide with, asked before the game's own search
 * (Particle.move: Entity.collideBoundingBox, whose iterator, shapes and lists are built for each particle on each tick, on the render
 * thread; most smoke is in plain air). The answer is then the movement unchanged, the one the search gives with no shape found.
 *
 * <p>Exact: the same cells as BlockCollisions walks (one more on each side of the box, for blocks taller than their cell), skipped for the
 * same reasons: no chunk, a corner, an edge that is no moving piston, a face whose block keeps to its cell. Any other block that isn't
 * air, whatever its shape, leaves the particle to the game's search, as do chunks of another class.
 *
 * <p>While the engine ticks its particles no block changes, so the answer for a range of cells is remembered until that tick's end (the
 * smoke of one fire shares its cells).
 *
 * @relies net.minecraft.client.particle.ParticleEngine.tick only from Minecraft.tick: no block changes until it returns
 * @relies net.minecraft.world.level.BlockCollisions.computeNext: the cells it walks and the ones it skips, copied here
 * @relies net.minecraft.world.entity.Entity.collideBoundingBox: gives the movement back unchanged when no shape is found
 */
public final class ParticleMove {
	private static final double EPS = 1.0E-7;
	private static final int SIZE = 4096;
	private static final long[] CELL = new long[SIZE];
	/** The range's size in cells (4 bits an axis), the tick above them. */
	private static final long[] KEY = new long[SIZE];
	private static final boolean[] FREE = new boolean[SIZE];
	private static long tick;
	/** The thread ticking the particles now. */
	private static Thread ticking;

	private ParticleMove() {
	}

	/** ParticleEngine.tick begins or ends. */
	public static void tick(boolean begins) {
		if (begins) tick++;
		ticking = begins ? Thread.currentThread() : null;
	}

	public static boolean free(Level level, AABB box, Vec3 move) {
		// (AABB.expandTowards, then BlockCollisions' cursor)
		int x0 = Mth.floor(box.minX + Math.min(move.x, 0.0) - EPS) - 1, x1 = Mth.floor(box.maxX + Math.max(move.x, 0.0) + EPS) + 1;
		int y0 = Mth.floor(box.minY + Math.min(move.y, 0.0) - EPS) - 1, y1 = Mth.floor(box.maxY + Math.max(move.y, 0.0) + EPS) + 1;
		int z0 = Mth.floor(box.minZ + Math.min(move.z, 0.0) - EPS) - 1, z1 = Mth.floor(box.maxZ + Math.max(move.z, 0.0) + EPS) + 1;
		int w = x1 - x0, h = y1 - y0, d = z1 - z0;
		if ((w | h | d) > 15 || ticking != Thread.currentThread()) return search(level, x0, y0, z0, x1, y1, z1);
		long cell = BlockPos.asLong(x0, y0, z0), key = tick << 12 | w << 8 | h << 4 | d;
		int i = (x0 * 31 + y0) * 31 + z0 & SIZE - 1;
		if (CELL[i] != cell || KEY[i] != key) {
			FREE[i] = search(level, x0, y0, z0, x1, y1, z1);
			CELL[i] = cell;
			KEY[i] = key;
		}
		return FREE[i];
	}

	private static boolean search(Level level, int x0, int y0, int z0, int x1, int y1, int z1) {
		for (int cx = SectionPos.blockToSectionCoord(x0); cx <= SectionPos.blockToSectionCoord(x1); cx++) {
			for (int cz = SectionPos.blockToSectionCoord(z0); cz <= SectionPos.blockToSectionCoord(z1); cz++) {
				Object got = level.getChunkForCollisions(cx, cz);
				if (got == null) continue;
				if (got.getClass() != LevelChunk.class) return false;
				LevelChunk chunk = (LevelChunk) got;
				LevelChunkSection[] sections = chunk.getSections();
				int bx = SectionPos.sectionToBlockCoord(cx), bz = SectionPos.sectionToBlockCoord(cz);
				for (int cy = SectionPos.blockToSectionCoord(y0); cy <= SectionPos.blockToSectionCoord(y1); cy++) {
					int i = chunk.getSectionIndexFromSectionY(cy);
					if (i < 0 || i >= sections.length || sections[i].hasOnlyAir()) continue;
					int by = SectionPos.sectionToBlockCoord(cy);
					for (int y = Math.max(y0, by); y <= Math.min(y1, by + 15); y++) {
						int ey = y == y0 || y == y1 ? 1 : 0;
						for (int z = Math.max(z0, bz); z <= Math.min(z1, bz + 15); z++) {
							int ez = z == z0 || z == z1 ? 1 : 0;
							for (int x = Math.max(x0, bx); x <= Math.min(x1, bx + 15); x++) {
								int type = (x == x0 || x == x1 ? 1 : 0) + ey + ez;
								if (type == 3) continue;
								BlockState s = sections[i].getBlockState(x & 15, y & 15, z & 15);
								if (s.isAir() || type == 1 && !s.hasLargeCollisionShape() || type == 2 && !s.is(Blocks.MOVING_PISTON)) continue;
								return false;
							}
						}
					}
				}
			}
		}
		return true;
	}
}
