package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;

/** The custom mesher can still provide one light value per corner on 26.4, which emits whole fluid faces. */
public final class FluidSmooth {
	private final BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();

	public void light(BlockAndTintGetter level, BlockPos block, float x, float y, float z, BakedQuad quad, int faceLight, QuadInstance out) {
		var a = quad.position(0);
		var b = quad.position(1);
		var c = quad.position(2);
		var d = quad.position(3);
		float x0 = a.x(), y0 = a.y(), z0 = a.z(), x1 = b.x(), y1 = b.y(), z1 = b.z();
		float x2 = c.x(), y2 = c.y(), z2 = c.z(), x3 = d.x(), y3 = d.y(), z3 = d.z();
		float ax = x1 - x0, ay = y1 - y0, az = z1 - z0, bx = x2 - x0, by = y2 - y0, bz = z2 - z0;
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (len < 1e-6F) {
			// (a degenerate first triangle: take the other diagonal)
			ax = x2 - x0; ay = y2 - y0; az = z2 - z0; bx = x3 - x0; by = y3 - y0; bz = z3 - z0;
			nx = ay * bz - az * by; ny = az * bx - ax * bz; nz = ax * by - ay * bx;
			len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		}
		if (len < 1e-6F) return;
		x += block.getX() & ~15;
		y += block.getY() & ~15;
		z += block.getZ() & ~15;
		for (int i = 0; i < 4; i++) {
			var p = quad.position(i);
			out.setLightCoords(i, smooth(level, faceLight, x + p.x(), y + p.y(), z + p.z(), nx / len, ny / len, nz / len));
		}
	}

	/** The corner at (x, y, z) (world blocks) of a face with outward normal n: its four outer neighbours' light, averaged. */
	private int smooth(BlockAndTintGetter level, int faceLight, float x, float y, float z, float nx, float ny, float nz) {
		// the outer layer: half a block out along the normal; the four cells: half a block either way along the two other axes
		double qx = x + nx * 0.5, qy = y + ny * 0.5, qz = z + nz * 0.5;
		int axis = Math.abs(nx) >= Math.abs(ny) && Math.abs(nx) >= Math.abs(nz) ? 0 : Math.abs(ny) >= Math.abs(nz) ? 1 : 2;
		int faceBlock = faceLight & 0xFFFF, faceSky = faceLight >>> 16 & 0xFFFF;
		int block = 0, sky = 0;
		for (int i = 0; i < 4; i++) {
			double da = (i & 1) == 0 ? -0.5 : 0.5, db = (i & 2) == 0 ? -0.5 : 0.5;
			double cx = qx, cy = qy, cz = qz;
			switch (axis) {
				case 0 -> { cy += da; cz += db; }
				case 1 -> { cx += da; cz += db; }
				default -> { cx += da; cy += db; }
			}
			this.cell.set(Math.floor(cx), Math.floor(cy), Math.floor(cz));
			int l = LightCoordsUtil.getLightCoords(level, this.cell);
			int lb = l & 0xFFFF, ls = l >>> 16 & 0xFFFF;
			if (lb == 0 && ls == 0 && level.getBlockState(this.cell).canOcclude()) {
				lb = faceBlock;
				ls = faceSky;
			}
			block += lb;
			sky += ls;
		}
		return (block >> 2) & 0xFFFF | ((sky >> 2) & 0xFFFF) << 16;
	}
}
