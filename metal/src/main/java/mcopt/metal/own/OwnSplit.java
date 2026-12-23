package mcopt.metal.own;

import java.util.ArrayList;
import java.util.List;
import mcopt.metal.cpu.RawMem;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * -Dmcopt.own.mesh.tSplit=true: Sodium's Block Transparency Limits, "Safe" (its quad splitting and BSP order). Where no order of a
 * section's translucent quads is right from every camera (OwnTopo found none: quads cutting through each other, as a waterlogged
 * stained glass pane through the water surface, or overlapping in a cycle), the quads are split along planes of the section's own flat
 * quads into a binary space partition: every node a plane, the quads on it, and the quads wholly in front of and wholly behind it; a quad
 * crossing a node's plane is cut in two there (positions, uv, colour and light interpolated along the cut edges). Drawn back to front,
 * the tree gives a right order for any camera: at each node the side away from the camera, the node's quads, then the camera's side.
 * The order then comes from the tree at each resort (O(n), no pairs), and a resort is needed only when the camera crosses one of the
 * tree's planes.
 *
 * <p>The cuts may add at most as many quads as the section had (Sodium's Safe limit: twice the quads in all); a section that would need
 * more keeps OwnTopo's or vanilla's order. A quad that isn't flat (a fluid top) is never used as a plane; if a plane crosses it, it is
 * cut as the two triangles it is drawn as. Quads no flat quad's plane separates (the bent ones in a leaf) are ordered by OwnTopo for the
 * camera, else by distance. Pieces are drawn as quads: a triangle as a quad with its last corner twice, a larger piece as a fan.
 * Changes the picture where vanilla's order was wrong.
 */
public final class OwnSplit {
	public static final boolean ON = Boolean.getBoolean("mcopt.own.mesh.tSplit") && OwnTopo.ON;  // (built on OwnTopo: tried where it finds no static order)
	/** Sections with more translucent quads than this aren't split (the tree's cost at compile). */
	static final int INPUT_MAX = Integer.getInteger("mcopt.own.mesh.tSplitMax", 2048);
	private static final float EPS = 0.001F;
	private static final int VB = OwnTerrain.VERTEX_BYTES;
	/** Planes tried per node for the split: the cheapest (fewest cuts, then the most even sides) wins. */
	private static final int CANDIDATES = 12;

	private OwnSplit() {
	}

	/**
	 * A convex polygon on one plane (or a bent quad, planar false): per vertex x, y, z, u, v and colour, light. Only a flat quad and its
	 * pieces split others (splitter): a bent quad's triangles are cut where needed but never cut anything themselves (their slopes
	 * would split a whole fluid surface).
	 */
	private static final class Poly {
		final float[] f;
		final int[] i;
		final int k;
		final boolean planar;
		boolean splitter;
		float nx, ny, nz, d;

		Poly(float[] f, int[] i, int k, boolean planar) {
			this.f = f;
			this.i = i;
			this.k = k;
			this.planar = planar;
		}

		float dist(int v, float nx, float ny, float nz, float d) {
			return nx * this.f[v * 5] + ny * this.f[v * 5 + 1] + nz * this.f[v * 5 + 2] - d;
		}
	}

	/** A node of the tree (a leaf: plane unused, its quads ordered for the camera). */
	private static final class Node {
		float nx, ny, nz, d;
		@Nullable Node front, back;
		final List<Poly> polys = new ArrayList<>();
		int[] quads = new int[0];
		boolean leaf;
	}

	/** A split section: its new quads (BLOCK vertices, malloc'd until free()), the tree, the planes a resort is decided on. */
	public static final class Tree {
		long vertices;
		final int n;
		private final Node root;
		/** The quads that draw nothing (no area): first in every order. */
		private final int[] empty;
		/** OwnTopo geometry of the new quads, for the leaves. */
		private final float[] geom;
		/** Every node plane and each multi-quad leaf's quad planes: (nx, ny, nz, d) each. */
		final float[] planes;

		private Tree(long vertices, int n, Node root, int[] empty, float[] geom, float[] planes) {
			this.vertices = vertices;
			this.n = n;
			this.root = root;
			this.empty = empty;
			this.geom = geom;
			this.planes = planes;
		}

		/** The new quads' vertex memory, once copied out. */
		public void free() {
			if (this.vertices != 0) MemoryUtil.nmemFree(this.vertices);
			this.vertices = 0;
		}

		/** The back-to-front order of the new quads for a camera (section-relative). */
		public int[] order(float cx, float cy, float cz) {
			int[] out = new int[this.n];
			int k = 0;
			for (int q : this.empty) out[k++] = q;
			k = this.walk(this.root, out, k, cx, cy, cz);
			return out;
		}

		private int walk(@Nullable Node node, int[] out, int k, float cx, float cy, float cz) {
			if (node == null) return k;
			if (node.leaf) return this.leaf(node.quads, out, k, cx, cy, cz);
			boolean inFront = node.nx * cx + node.ny * cy + node.nz * cz - node.d >= 0;
			k = this.walk(inFront ? node.back : node.front, out, k, cx, cy, cz);
			for (int q : node.quads) out[k++] = q;
			return this.walk(inFront ? node.front : node.back, out, k, cx, cy, cz);
		}

		/** A leaf's quads for the camera: OwnTopo's order, else farthest centre first. */
		private int leaf(int[] quads, int[] out, int k, float cx, float cy, float cz) {
			int m = quads.length;
			if (m == 1) {
				out[k++] = quads[0];
				return k;
			}
			float[] g = new float[m * OwnTopo.STRIDE];
			for (int j = 0; j < m; j++) System.arraycopy(this.geom, quads[j] * OwnTopo.STRIDE, g, j * OwnTopo.STRIDE, OwnTopo.STRIDE);
			float[] far = new float[m];
			Integer[] byFar = new Integer[m];
			for (int j = 0; j < m; j++) {
				int o = j * OwnTopo.STRIDE;
				float x = (g[o] + g[o + 3] + g[o + 6] + g[o + 9]) * 0.25F - cx, y = (g[o + 1] + g[o + 4] + g[o + 7] + g[o + 10]) * 0.25F - cy;
				float z = (g[o + 2] + g[o + 5] + g[o + 8] + g[o + 11]) * 0.25F - cz;
				far[j] = x * x + y * y + z * z;
				byFar[j] = j;
			}
			java.util.Arrays.sort(byFar, (a, b) -> Float.compare(far[b], far[a]));
			int[] rank = new int[m];
			for (int r = 0; r < m; r++) rank[byFar[r]] = r;
			int[] order = OwnTopo.dynamicOrder(g, m, rank, cx, cy, cz);
			for (int r = 0; r < m; r++) out[k++] = quads[order != null ? order[r] : byFar[r]];
			return k;
		}
	}

	/**
	 * The tree of the n quads of BLOCK vertices at src (g: their OwnTopo geometry), or null: nothing to split along (no flat quad), or
	 * more than twice the quads needed.
	 */
	public static @Nullable Tree build(long src, int n, float[] g) {
		if (n > INPUT_MAX) return null;
		List<Poly> polys = new ArrayList<>(n);
		List<Poly> emptyPolys = new ArrayList<>();
		boolean anyFlat = false;
		for (int q = 0; q < n; q++) {
			Poly p = read(src + (long) q * OwnTerrain.QUAD_BYTES, g, q * OwnTopo.STRIDE);
			if (p == null) emptyPolys.add(read(src + (long) q * OwnTerrain.QUAD_BYTES));
			else {
				polys.add(p);
				anyFlat |= p.planar;
			}
		}
		if (!anyFlat) return null;
		int[] budget = {n};  // (quads the cuts may still add)
		Node root;
		try {
			root = node(polys, budget);
		} catch (OverBudget e) {
			return null;
		}
		// the new quads: the empty ones first, then the tree's, each node's in place
		List<Poly> out = new ArrayList<>(n + n);
		out.addAll(emptyPolys);
		int[] empty = new int[emptyPolys.size()];
		for (int j = 0; j < empty.length; j++) empty[j] = j;
		int count = emit(root, out, empty.length);
		long mem = MemoryUtil.nmemAlloc((long) Math.max(1, count) * OwnTerrain.QUAD_BYTES);
		int q = 0;
		for (Poly p : out) q = write(p, mem, q);
		float[] geom = OwnTopo.geometry(mem, count);
		List<float[]> planes = new ArrayList<>();
		collectPlanes(root, planes, geom);
		float[] pl = new float[planes.size() * 4];
		for (int j = 0; j < planes.size(); j++) System.arraycopy(planes.get(j), 0, pl, j * 4, 4);
		return new Tree(mem, count, root, empty, geom, pl);
	}

	private static final class OverBudget extends RuntimeException {
		OverBudget() {
			super(null, null, false, false);
		}
	}

	/** A node over polys: the cheapest flat quad's plane among a few tried; a leaf if none is left. */
	private static Node node(List<Poly> polys, int[] budget) {
		Node node = new Node();
		List<Poly> flat = new ArrayList<>();
		for (Poly p : polys) if (p.splitter) flat.add(p);
		if (flat.isEmpty() || polys.size() == 1) {
			node.leaf = true;
			node.polys.addAll(polys);
			return node;
		}
		Poly best = null;
		long bestScore = Long.MAX_VALUE;
		int step = Math.max(1, flat.size() / CANDIDATES);
		for (int c = 0; c < flat.size(); c += step) {
			Poly s = flat.get(c);
			int cuts = 0, front = 0, back = 0;
			for (Poly p : polys) {
				int side = side(p, s.nx, s.ny, s.nz, s.d);
				if (side == 2) cuts++;
				else if (side == 1) front++;
				else if (side == -1) back++;
			}
			// (an axis plane preferred on a tie: the section's own grid)
			boolean axis = Math.abs(s.nx) == 1 || Math.abs(s.ny) == 1 || Math.abs(s.nz) == 1;
			long score = cuts * 8L * polys.size() + Math.abs(front - back) * 2L + (axis ? 0 : 1);
			if (score < bestScore) {
				bestScore = score;
				best = s;
			}
		}
		node.nx = best.nx;
		node.ny = best.ny;
		node.nz = best.nz;
		node.d = best.d;
		List<Poly> front = new ArrayList<>(), back = new ArrayList<>();
		ArrayList<Poly> work = new ArrayList<>(polys);
		for (int w = 0; w < work.size(); w++) {
			Poly p = work.get(w);
			int side = side(p, node.nx, node.ny, node.nz, node.d);
			if (side == 0) node.polys.add(p);
			else if (side == 1) front.add(p);
			else if (side == -1) back.add(p);
			else if (!p.planar) {
				// a bent quad across the plane: cut as the two triangles it is drawn as
				if (--budget[0] < 0) throw new OverBudget();
				Poly t0 = sub(p, 0, 1, 2), t1 = sub(p, 2, 3, 0);
				if (t0 != null) work.add(t0);  // (a triangle with no area draws nothing: dropped)
				if (t1 != null) work.add(t1);
			} else {
				Poly[] halves = cut(p, node.nx, node.ny, node.nz, node.d);
				budget[0] -= quads(halves[0]) + quads(halves[1]) - quads(p);
				if (budget[0] < 0) throw new OverBudget();
				front.add(halves[0]);
				back.add(halves[1]);
			}
		}
		if (node.polys.isEmpty()) node.polys.add(best);  // (never: the plane's own quad lies on it)
		node.front = front.isEmpty() ? null : node(front, budget);
		node.back = back.isEmpty() ? null : node(back, budget);
		return node;
	}

	/** The side of the plane p lies on: 1 in front, -1 behind, 0 on it, 2 across. */
	private static int side(Poly p, float nx, float ny, float nz, float d) {
		boolean f = false, b = false;
		for (int v = 0; v < p.k; v++) {
			float s = p.dist(v, nx, ny, nz, d);
			if (s > EPS) f = true;
			else if (s < -EPS) b = true;
		}
		return f && b ? 2 : f ? 1 : b ? -1 : 0;
	}

	/** Quads a polygon of p's size is drawn as. */
	private static int quads(Poly p) {
		return p.k <= 4 ? 1 : (p.k - 1) / 2;
	}

	/** p cut by the plane: its part in front, its part behind (each a convex polygon, the winding kept). */
	private static Poly[] cut(Poly p, float nx, float ny, float nz, float d) {
		float[] ff = new float[(p.k + 2) * 5], bf = new float[(p.k + 2) * 5];
		int[] fi = new int[(p.k + 2) * 2], bi = new int[(p.k + 2) * 2];
		int fk = 0, bk = 0;
		for (int v = 0; v < p.k; v++) {
			int w = (v + 1) % p.k;
			float sv = p.dist(v, nx, ny, nz, d), sw = p.dist(w, nx, ny, nz, d);
			if (sv >= -EPS) fk = copy(p, v, ff, fi, fk);
			if (sv <= EPS) bk = copy(p, v, bf, bi, bk);
			if (sv > EPS && sw < -EPS || sv < -EPS && sw > EPS) {
				float t = sv / (sv - sw);
				fk = lerp(p, v, w, t, ff, fi, fk);
				bk = lerp(p, v, w, t, bf, bi, bk);
			}
		}
		Poly front = plane(new Poly(ff, fi, fk, true), p), back = plane(new Poly(bf, bi, bk, true), p);
		front.splitter = back.splitter = p.splitter;
		return new Poly[] {front, back};
	}

	private static int copy(Poly p, int v, float[] f, int[] i, int k) {
		System.arraycopy(p.f, v * 5, f, k * 5, 5);
		i[k * 2] = p.i[v * 2];
		i[k * 2 + 1] = p.i[v * 2 + 1];
		return k + 1;
	}

	/** The point t of the way from vertex v to w: positions and uv linear, colour and light per channel (rounded). */
	private static int lerp(Poly p, int v, int w, float t, float[] f, int[] i, int k) {
		for (int c = 0; c < 5; c++) f[k * 5 + c] = p.f[v * 5 + c] + (p.f[w * 5 + c] - p.f[v * 5 + c]) * t;
		int ca = p.i[v * 2], cb = p.i[w * 2], col = 0;
		for (int s = 0; s < 32; s += 8) col |= Math.round((ca >>> s & 255) + ((cb >>> s & 255) - (ca >>> s & 255)) * t) << s;
		int la = p.i[v * 2 + 1], lb = p.i[w * 2 + 1], lit = 0;
		for (int s = 0; s < 32; s += 16) lit |= (Math.round((la >>> s & 0xFFFF) + ((lb >>> s & 0xFFFF) - (la >>> s & 0xFFFF)) * t) & 0xFFFF) << s;
		i[k * 2] = col;
		i[k * 2 + 1] = lit;
		return k + 1;
	}

	/** child on the plane of its parent. */
	private static Poly plane(Poly child, Poly parent) {
		child.nx = parent.nx;
		child.ny = parent.ny;
		child.nz = parent.nz;
		child.d = parent.d;
		return child;
	}

	/** The triangle a, b, c of a bent quad, with its own plane; null if it has no area. */
	private static @Nullable Poly sub(Poly p, int a, int b, int c) {
		float[] f = new float[15];
		int[] i = new int[6];
		int k = copy(p, a, f, i, 0);
		k = copy(p, b, f, i, k);
		k = copy(p, c, f, i, k);
		Poly t = new Poly(f, i, k, true);
		float ax = f[5] - f[0], ay = f[6] - f[1], az = f[7] - f[2], bx = f[10] - f[0], by = f[11] - f[1], bz = f[12] - f[2];
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (len < 1e-9F) return null;
		t.nx = nx / len;
		t.ny = ny / len;
		t.nz = nz / len;
		t.d = t.nx * f[0] + t.ny * f[1] + t.nz * f[2];
		return t;
	}

	/** Quad q (at o in g: OwnTopo's geometry) as a polygon; null if it has no area. */
	private static @Nullable Poly read(long a, float[] g, int o) {
		float kind = g[o + 20];
		if (kind < 0) return null;
		Poly p = read(a);
		Poly out = new Poly(p.f, p.i, 4, kind == 0);
		out.splitter = kind == 0;
		out.nx = g[o + 12];
		out.ny = g[o + 13];
		out.nz = g[o + 14];
		out.d = g[o + 15];
		return out;
	}

	private static Poly read(long a) {
		float[] f = new float[20];
		int[] i = new int[8];
		for (int v = 0; v < 4; v++) {
			long p = a + (long) v * VB;
			f[v * 5] = RawMem.getFloat(p);
			f[v * 5 + 1] = RawMem.getFloat(p + 4);
			f[v * 5 + 2] = RawMem.getFloat(p + 8);
			f[v * 5 + 3] = RawMem.getFloat(p + 16);
			f[v * 5 + 4] = RawMem.getFloat(p + 20);
			i[v * 2] = RawMem.getInt(p + 12);
			i[v * 2 + 1] = RawMem.getInt(p + 24);
		}
		return new Poly(f, i, 4, false);
	}

	/** The tree's polygons in place (node by node) from quad index next on, each node's quad indices recorded; returns the count. */
	private static int emit(@Nullable Node node, List<Poly> out, int next) {
		if (node == null) return next;
		int first = next;
		for (Poly p : node.polys) {
			out.add(p);
			next += quads(p);
		}
		node.quads = new int[next - first];
		for (int j = 0; j < node.quads.length; j++) node.quads[j] = first + j;
		node.polys.clear();
		next = emit(node.front, out, next);
		return emit(node.back, out, next);
	}

	/** p's quads at quad q of mem: a quad as is, a triangle with its last corner twice, a larger polygon as a fan from its first corner. */
	private static int write(Poly p, long mem, int q) {
		if (p.k == 4) {
			for (int v = 0; v < 4; v++) vertex(p, v, mem + (long) q * OwnTerrain.QUAD_BYTES + (long) v * VB);
			return q + 1;
		}
		for (int j = 1; j < p.k - 1; j += 2) {
			int c = Math.min(j + 2, p.k - 1);
			long base = mem + (long) q * OwnTerrain.QUAD_BYTES;
			vertex(p, 0, base);
			vertex(p, j, base + VB);
			vertex(p, j + 1, base + 2L * VB);
			vertex(p, c, base + 3L * VB);
			q++;
		}
		return q;
	}

	private static void vertex(Poly p, int v, long a) {
		RawMem.putFloat(a, p.f[v * 5]);
		RawMem.putFloat(a + 4, p.f[v * 5 + 1]);
		RawMem.putFloat(a + 8, p.f[v * 5 + 2]);
		RawMem.putInt(a + 12, p.i[v * 2]);
		RawMem.putFloat(a + 16, p.f[v * 5 + 3]);
		RawMem.putFloat(a + 20, p.f[v * 5 + 4]);
		RawMem.putInt(a + 24, p.i[v * 2 + 1]);
	}

	/** The planes a resort depends on: every node's, and in a leaf of several quads each quad's (the leaf's camera order changes there). */
	private static void collectPlanes(@Nullable Node node, List<float[]> planes, float[] geom) {
		if (node == null) return;
		if (node.leaf) {
			if (node.quads.length > 1) {
				for (int q : node.quads) {
					int o = q * OwnTopo.STRIDE;
					planes.add(new float[] {geom[o + 12], geom[o + 13], geom[o + 14], geom[o + 15]});
					if (geom[o + 20] == 1) planes.add(new float[] {geom[o + 16], geom[o + 17], geom[o + 18], geom[o + 19]});
				}
			}
			return;
		}
		planes.add(new float[] {node.nx, node.ny, node.nz, node.d});
		collectPlanes(node.front, planes, geom);
		collectPlanes(node.back, planes, geom);
	}
}
