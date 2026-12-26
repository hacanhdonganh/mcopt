package mcopt.metal.cpu;

import java.lang.reflect.Method;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.LongAdder;
import org.lwjgl.system.MemoryUtil;

/**
 * -Dmcopt.cpu.clouds=true: CloudRenderer.buildMesh (run when the clouds or the camera cross a 12-block cell, or the camera
 * crosses the cloud layer: about once a second while flying; up to tens of thousands of cells at a far cloud range) writes its 3-byte
 * faces through a pointer instead of three bounds-checked ByteBuffer.put calls a face, as Sodium's cloud path does.
 *
 * <p>Bit-identical: vanilla's loops in vanilla's order, its cell tests and encoding, the same faces. (Sodium's version gives only the
 * four cells next to the camera's their interior faces, vanilla the eight around it; this keeps vanilla's.) A face that wouldn't fit
 * throws BufferOverflowException as the put would; a buffer that isn't direct takes vanilla's path.
 *
 * @relies net.minecraft.client.renderer.CloudRenderer.buildMesh: its loops and encoding are copied here
 * @relies net.minecraft.client.renderer.CloudRenderer.tryBuildCell: its loops and encoding are copied here
 * @relies net.minecraft.client.renderer.CloudRenderer.buildFlatCell: its loops and encoding are copied here
 * @relies net.minecraft.client.renderer.CloudRenderer.buildExtrudedCell: its loops and encoding are copied here
 * @relies net.minecraft.client.renderer.CloudRenderer.encodeFace: its loops and encoding are copied here
 */
public final class FastClouds {
	private static final String PROP = System.getProperty("mcopt.cpu.clouds", "");
	public static final boolean ON = PROP.equals("true");
	/** CloudRenderer's FLAG_INSIDE_FACE, FLAG_USE_TOP_COLOR. */
	private static final int INSIDE = 16, TOP_COLOR = 32;
	/** Direction's 3D data values: DOWN, UP, NORTH, SOUTH, WEST, EAST (Direction.values()'s order, which the interior faces follow). */
	private static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
	/** CloudRenderer.RelativeCameraPos (package-private): its two constants buildMesh tests, found by name on first use. */
	private static Object above, below;

	private FastClouds() {
	}

	private static void constants(Object relativePos) {
		if (above != null) return;
		for (Object c : relativePos.getClass().getEnumConstants()) {
			String name = ((Enum<?>) c).name();
			if (name.equals("ABOVE_CLOUDS")) above = c;
			else if (name.equals("BELOW_CLOUDS")) below = c;
		}
		if (above == null || below == null) throw new IllegalStateException("mcopt-cpu clouds: CloudRenderer.RelativeCameraPos has no ABOVE_CLOUDS / BELOW_CLOUDS");
	}

	/**
	 * CloudRenderer.buildMesh into faceBuffer from its position on (left after the last face). False: not a direct buffer (the caller
	 * runs vanilla's).
	 */
	public static boolean build(ByteBuffer faceBuffer, Object relativePos, int centerCellX, int centerCellZ, boolean extrude, int radiusCells,
		long[] cells, int textureWidth, int textureHeight) {
		if (!faceBuffer.isDirect()) return false;
		constants(relativePos);
		boolean up = relativePos != below, down = relativePos != above;
		long base = MemoryUtil.memAddress0(faceBuffer);
		int pos = faceBuffer.position(), limit = faceBuffer.limit();
		int r2 = radiusCells * radiusCells;
		for (int ring = 0; ring <= 2 * radiusCells; ring++) {
			// vanilla walks x over [-ring, ring] and keeps z = ring - |x| in [0, radius] inside the circle: z <= radius is |x| >= ring - radius,
			// so past ring = radius the middle of the row is skipped (two runs, in vanilla's ascending order); the circle test stays per cell
			int inner = ring - radiusCells;
			for (int relativeCellX = -ring; relativeCellX <= ring; relativeCellX++) {
				if (inner > 0 && relativeCellX > -inner && relativeCellX < inner) relativeCellX = inner;
				int relativeCellZ = ring - Math.abs(relativeCellX);
				if (relativeCellX * relativeCellX + relativeCellZ * relativeCellZ <= r2) {
					if (relativeCellZ != 0) pos = cell(base, pos, limit, up, down, centerCellX, centerCellZ, extrude, relativeCellX, textureWidth, -relativeCellZ, textureHeight, cells);
					pos = cell(base, pos, limit, up, down, centerCellX, centerCellZ, extrude, relativeCellX, textureWidth, relativeCellZ, textureHeight, cells);
				}
			}
		}
		faceBuffer.position(pos);
		return true;
	}

	/** CloudRenderer.tryBuildCell, buildFlatCell and buildExtrudedCell. */
	private static int cell(long base, int pos, int limit, boolean up, boolean down, int cellX, int cellZ, boolean extrude, int x, int textureWidth, int z,
		int textureHeight, long[] cells) {
		// (floorMod by a power of two is the low bits, negatives included)
		int indexX = (textureWidth & textureWidth - 1) == 0 ? cellX + x & textureWidth - 1 : Math.floorMod(cellX + x, textureWidth);
		int indexY = (textureHeight & textureHeight - 1) == 0 ? cellZ + z & textureHeight - 1 : Math.floorMod(cellZ + z, textureHeight);
		long cellData = cells[indexX + indexY * textureWidth];
		if (cellData == 0L) return pos;
		if (!extrude) return face(base, pos, limit, x, z, DOWN | TOP_COLOR);
		if (up) pos = face(base, pos, limit, x, z, UP);
		if (down) pos = face(base, pos, limit, x, z, DOWN);
		// (CloudRenderer.isNorthEmpty, isSouthEmpty, isWestEmpty, isEastEmpty)
		if ((cellData >> 3 & 1L) != 0L && z > 0) pos = face(base, pos, limit, x, z, NORTH);
		if ((cellData >> 1 & 1L) != 0L && z < 0) pos = face(base, pos, limit, x, z, SOUTH);
		if ((cellData & 1L) != 0L && x > 0) pos = face(base, pos, limit, x, z, WEST);
		if ((cellData >> 2 & 1L) != 0L && x < 0) pos = face(base, pos, limit, x, z, EAST);
		if (Math.abs(x) <= 1 && Math.abs(z) <= 1) {
			for (int d = DOWN; d <= EAST; d++) pos = face(base, pos, limit, x, z, d | INSIDE);
		}
		return pos;
	}

	/** CloudRenderer.encodeFace (dirAndFlags: the direction's 3D data value | flags). */
	private static int face(long base, int pos, int limit, int x, int z, int dirAndFlags) {
		if (limit - pos < 3) throw new BufferOverflowException();
		dirAndFlags |= (x & 1) << 7;
		dirAndFlags |= (z & 1) << 6;
		long p = base + pos;
		RawMem.putByte(p, (byte) (x >> 1));
		RawMem.putByte(p + 1, (byte) (z >> 1));
		RawMem.putByte(p + 2, (byte) dirAndFlags);
		return pos + 3;
	}
}
