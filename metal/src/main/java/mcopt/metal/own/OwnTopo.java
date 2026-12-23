package mcopt.metal.own;

import mcopt.metal.cpu.RawMem;
import org.jspecify.annotations.Nullable;

/**
 * -Dmcopt.own.mesh.tTopo=true: Sodium's topological translucent order (its TopoGraphSorting, static and dynamic). Vanilla orders a
 * section's translucent quads by the distance of their centres from the camera, which is wrong wherever a big quad and a small one
 * overlap (a pane beside a glass block, water against stained glass, ice under a pane): the farther centre can belong to the nearer
 * quad. The translucent pass culls back faces, so a quad is seen only from the front of its plane, and quad b can cover quad a from a
 * camera only if part of b lies in front of a's plane and part of a behind b's plane; then a must be drawn before b. Ordering by these
 * constraints (back to front) is right from every such camera; where they don't constrain two quads, vanilla's order is kept.
 *
 * <ul>
 * <li>Static: with no camera, every pair that could ever constrain one another. If that order exists (no cycle), it is right from
 * anywhere: the section is never resorted (as tStatic). Tried up to Sodium's sizes by the number of distinct facings (2: 250 quads,
 * 3: 100, 4: 50, more: 30).</li>
 * <li>Dynamic: else, at each compile and resort, with the camera, among the quads facing it (the others are culled: drawn first, in
 * vanilla's order); up to DYNAMIC_MAX quads. A cycle there (quads cutting through each other) keeps vanilla's order.</li>
 * </ul>
 *
 * <p>A quad that isn't flat (a fluid top with four corner heights) is tested as the two triangles it is drawn as. With a camera, a pair is
 * also let go when an axis plane between their boxes has the camera on the farther one's side (Sodium's separators): no ray from the
 * camera to it passes the other. The tests only ever add constraints a camera could need, so an order found is right; extra ones can
 * only make it fail (vanilla's order then). Changes the picture where vanilla's order was wrong.
 */
public final class OwnTopo {
	public static final boolean ON = Boolean.getBoolean("mcopt.own.mesh.tTopo");
	/** A point counts as in front of (behind) a plane only beyond this (Sodium's half-space epsilon): touching quads don't constrain. */
	private static final float EPS = 0.001F;
	/**
	 * Floats per quad in a geometry array: 4 corners (x, y, z); the plane (unit normal, offset) of triangle 0-1-2, or of the whole quad
	 * when it is flat; the plane of triangle 2-3-0; its kind (FLAT, BENT, NONE); its box (lo x, y, z, hi x, y, z).
	 */
	static final int STRIDE = 27;
	private static final int P0 = 12, P1 = 16, KIND = 20, BOX = 21;
	private static final float FLAT = 0, BENT = 1, NONE = -1;
	private static final int[] ALL = {0, 1, 2, 3}, T0 = {0, 1, 2}, T1 = {2, 3, 0};
	static final int DYNAMIC_MAX = Integer.getInteger("mcopt.own.mesh.tTopoMax", 256);

	private OwnTopo() {
	}

	/** The geometry of n quads of vanilla's BLOCK vertices at src (position floats first, OwnTerrain.VERTEX_BYTES apart). */
	static float[] geometry(long src, int n) {
		float[] g = new float[n * STRIDE];
		for (int q = 0; q < n; q++) {
			int o = q * STRIDE;
			long a = src + (long) q * OwnTerrain.QUAD_BYTES;
			for (int v = 0; v < 4; v++) {
				long p = a + (long) v * OwnTerrain.VERTEX_BYTES;
				g[o + v * 3] = RawMem.getFloat(p);
				g[o + v * 3 + 1] = RawMem.getFloat(p + 4);
				g[o + v * 3 + 2] = RawMem.getFloat(p + 8);
			}
			shape(g, o);
		}
		return g;
	}

	/**
	 * The quad at o as drawn: two triangles, 0-1-2 and 2-3-0, each seen from the side its winding faces (back faces culled). A flat one is
	 * one plane through all four corners; a bent one (a fluid top with four corner heights) keeps a plane per triangle.
	 */
	private static void shape(float[] g, int o) {
		for (int c = 0; c < 3; c++) {
			float lo = g[o + c], hi = g[o + c];
			for (int v = 1; v < 4; v++) {
				lo = Math.min(lo, g[o + v * 3 + c]);
				hi = Math.max(hi, g[o + v * 3 + c]);
			}
			g[o + BOX + c] = lo;
			g[o + BOX + 3 + c] = hi;
		}
		boolean t0 = triangle(g, o, T0, o + P0), t1 = triangle(g, o, T1, o + P1);
		if (!t0 && !t1) {
			g[o + KIND] = NONE;  // (no area: draws nothing, constrains nothing)
			return;
		}
		if (t0 && t1 && Math.abs(g[o + P0] - g[o + P1]) < 1e-5F && Math.abs(g[o + P0 + 1] - g[o + P1 + 1]) < 1e-5F
			&& Math.abs(g[o + P0 + 2] - g[o + P1 + 2]) < 1e-5F && Math.abs(g[o + P0 + 3] - g[o + P1 + 3]) < 1e-5F) {
			g[o + KIND] = FLAT;
			return;
		}
		g[o + KIND] = BENT;
	}

	/** The plane of the quad's triangle (corners t) into g at p; false (a zero normal written) if it has no area. */
	private static boolean triangle(float[] g, int o, int[] t, int p) {
		int i0 = o + t[0] * 3, i1 = o + t[1] * 3, i2 = o + t[2] * 3;
		float ax = g[i1] - g[i0], ay = g[i1 + 1] - g[i0 + 1], az = g[i1 + 2] - g[i0 + 2];
		float bx = g[i2] - g[i0], by = g[i2 + 1] - g[i0 + 1], bz = g[i2 + 2] - g[i0 + 2];
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (len < 1e-9F) {
			g[p] = g[p + 1] = g[p + 2] = g[p + 3] = 0;
			return false;
		}
		nx /= len;
		ny /= len;
		nz /= len;
		g[p] = nx;
		g[p + 1] = ny;
		g[p + 2] = nz;
		g[p + 3] = (nx * (g[i0] + g[i1] + g[i2]) + ny * (g[i0 + 1] + g[i1 + 1] + g[i2 + 1]) + nz * (g[i0 + 2] + g[i1 + 2] + g[i2 + 2])) / 3;
		return true;
	}

	/** Whether the plane at p (non-zero) may be seen from the front at the camera. */
	private static boolean facesFrom(float[] g, int p, float cx, float cy, float cz) {
		return (g[p] != 0 || g[p + 1] != 0 || g[p + 2] != 0) && g[p] * cx + g[p + 1] * cy + g[p + 2] * cz - g[p + 3] > 0;
	}

	/** Whether some corner (of the quad at o, corners vs) lies more than EPS in front of (sign 1) or behind (sign -1) the plane at p. */
	private static boolean beyond(float[] g, int o, int[] vs, int p, int sign) {
		float nx = g[p], ny = g[p + 1], nz = g[p + 2], d = g[p + 3];
		for (int v : vs) {
			float s = (nx * g[o + v * 3] + ny * g[o + v * 3 + 1] + nz * g[o + v * 3 + 2] - d) * sign;
			if (s > EPS) return true;
		}
		return false;
	}

	/**
	 * Whether quad b (at bo) could cover quad a (at ao): then a is drawn first. For some piece of each (the flat quad, or a triangle of a
	 * bent one; with a camera only pieces facing it), part of b's piece lies in front of a's and part of a's behind b's. With a camera,
	 * also not if an axis plane between their boxes has the camera on a's side (the rays to a never reach b).
	 */
	private static boolean before(float[] g, int ao, int bo, boolean camera, float cx, float cy, float cz) {
		if (g[ao + KIND] == NONE || g[bo + KIND] == NONE) return false;
		if (camera) {
			for (int c = 0; c < 3; c++) {
				float cc = c == 0 ? cx : c == 1 ? cy : cz;
				if (g[ao + BOX + 3 + c] <= g[bo + BOX + c] && cc < g[bo + BOX + c]) return false;
				if (g[ao + BOX + c] >= g[bo + BOX + 3 + c] && cc > g[bo + BOX + 3 + c]) return false;
			}
		}
		boolean aFlat = g[ao + KIND] == FLAT, bFlat = g[bo + KIND] == FLAT;
		for (int ia = 0; ia < (aFlat ? 1 : 2); ia++) {
			int pa = ao + (ia == 0 ? P0 : P1);
			int[] va = aFlat ? ALL : ia == 0 ? T0 : T1;
			if (g[pa] == 0 && g[pa + 1] == 0 && g[pa + 2] == 0) continue;
			if (camera && !facesFrom(g, pa, cx, cy, cz)) continue;
			for (int ib = 0; ib < (bFlat ? 1 : 2); ib++) {
				int pb = bo + (ib == 0 ? P0 : P1);
				int[] vb = bFlat ? ALL : ib == 0 ? T0 : T1;
				if (g[pb] == 0 && g[pb + 1] == 0 && g[pb + 2] == 0) continue;
				if (camera && !facesFrom(g, pb, cx, cy, cz)) continue;
				if (beyond(g, bo, vb, pa, 1) && beyond(g, ao, va, pb, -1)) return true;
			}
		}
		return false;
	}

	/** Whether the camera may see the quad at o (some piece's front). */
	private static boolean faces(float[] g, int o, float cx, float cy, float cz) {
		if (g[o + KIND] == NONE) return false;
		return facesFrom(g, o + P0, cx, cy, cz) || g[o + KIND] == BENT && facesFrom(g, o + P1, cx, cy, cz);
	}

	/** The static order of the n quads of g (back to front), vanilla's rank (rank[q]: q's place in vanilla's order) breaking ties; null if none. */
	static int @Nullable [] staticOrder(float[] g, int n, int[] rank) {
		if (n == 0) return null;
		if (onePlane(g, n)) {
			// (all on one plane, either facing: nothing in front of anything, any order is right; vanilla's kept, no pairs tested)
			int[] out = new int[n];
			for (int q = 0; q < n; q++) out[rank[q]] = q;
			return out;
		}
		if (n > staticLimit(g, n)) return null;
		return order(g, n, rank, false, 0, 0, 0);
	}

	/** The order of the n quads of g from the camera (section-relative), as staticOrder; null if the quads facing it allow none. */
	static int @Nullable [] dynamicOrder(float[] g, int n, int[] rank, float cx, float cy, float cz) {
		if (n == 0 || n > DYNAMIC_MAX) return null;
		return order(g, n, rank, true, cx, cy, cz);
	}

	/** Whether every quad is flat and on the first one's plane (facing either way): a water surface with its underside, a flat pane row. */
	private static boolean onePlane(float[] g, int n) {
		if (g[KIND] != FLAT) return false;
		float nx = g[P0], ny = g[P0 + 1], nz = g[P0 + 2], d = g[P0 + 3];
		for (int q = 1; q < n; q++) {
			int o = q * STRIDE;
			if (g[o + KIND] != FLAT) return false;
			float s = g[o + P0] * nx + g[o + P0 + 1] * ny + g[o + P0 + 2] * nz;  // (+1 same facing, -1 reverse)
			if (Math.abs(Math.abs(s) - 1) > 1e-5F || Math.abs(g[o + P0 + 3] - Math.signum(s) * d) > 1e-5F) return false;
		}
		return true;
	}

	/** Sodium's static attempt sizes by the number of distinct facings (normals to 1/1000). */
	private static int staticLimit(float[] g, int n) {
		long[] seen = new long[6];
		int distinct = 0;
		for (int q = 0; q < n && distinct <= 5; q++) {
			int o = q * STRIDE;
			long key = (long) Math.round(g[o + P0] * 1000) * 4_000_000L + (long) Math.round(g[o + P0 + 1] * 1000) * 2000L + Math.round(g[o + P0 + 2] * 1000);
			boolean known = false;
			for (int i = 0; i < distinct; i++) known |= seen[i] == key;
			if (!known && distinct < 6) seen[distinct] = key;
			if (!known) distinct++;
		}
		return distinct <= 2 ? 250 : distinct == 3 ? 100 : distinct == 4 ? 50 : 30;
	}

	private static int @Nullable [] order(float[] g, int n, int[] rank, boolean camera, float cx, float cy, float cz) {
		boolean[] live = new boolean[n];
		int liveCount = 0;
		for (int q = 0; q < n; q++) {
			live[q] = !camera || faces(g, q * STRIDE, cx, cy, cz);
			if (live[q]) liveCount++;
		}
		int words = (n + 63) >>> 6;
		long[] after = new long[n * words];  // after[a]: the quads drawn after a
		int[] pending = new int[n];  // how many quads must come before each
		for (int a = 0; a < n; a++) {
			if (!live[a]) continue;
			int ao = a * STRIDE;
			for (int b = a + 1; b < n; b++) {
				if (!live[b]) continue;
				int bo = b * STRIDE;
				boolean ab = before(g, ao, bo, camera, cx, cy, cz), ba = before(g, bo, ao, camera, cx, cy, cz);
				if (ab && ba) return null;  // (they cut through each other, or wrap round: no order)
				if (ab) {
					after[a * words + (b >>> 6)] |= 1L << b;
					pending[b]++;
				} else if (ba) {
					after[b * words + (a >>> 6)] |= 1L << a;
					pending[a]++;
				}
			}
		}
		int[] out = new int[n];
		int k = 0;
		// culled quads first (they draw nothing), in vanilla's order
		if (liveCount < n) {
			int[] byRank = new int[n];
			for (int q = 0; q < n; q++) byRank[rank[q]] = q;
			for (int r = 0; r < n; r++) if (!live[byRank[r]]) out[k++] = byRank[r];
		}
		// Kahn's sort, the ready quad earliest in vanilla's order first (a binary heap on rank)
		int[] heap = new int[liveCount];
		int size = 0;
		for (int q = 0; q < n; q++) if (live[q] && pending[q] == 0) size = push(heap, size, q, rank);
		while (size > 0) {
			int q = heap[0];
			size = pop(heap, size, rank);
			out[k++] = q;
			int base = q * words;
			for (int w = 0; w < words; w++) {
				long bits = after[base + w];
				while (bits != 0) {
					int b = (w << 6) + Long.numberOfTrailingZeros(bits);
					bits &= bits - 1;
					if (--pending[b] == 0) size = push(heap, size, b, rank);
				}
			}
		}
		return k == n ? out : null;  // (fewer: a cycle)
	}

	private static int push(int[] heap, int size, int q, int[] rank) {
		int i = size++;
		while (i > 0) {
			int parent = (i - 1) >>> 1;
			if (rank[heap[parent]] <= rank[q]) break;
			heap[i] = heap[parent];
			i = parent;
		}
		heap[i] = q;
		return size;
	}

	private static int pop(int[] heap, int size, int[] rank) {
		int last = heap[--size];
		int i = 0;
		while (true) {
			int c = 2 * i + 1;
			if (c >= size) break;
			if (c + 1 < size && rank[heap[c + 1]] < rank[heap[c]]) c++;
			if (rank[heap[c]] >= rank[last]) break;
			heap[i] = heap[c];
			i = c;
		}
		if (size > 0) heap[i] = last;
		return size;
	}
}
