package mcopt.metal.own;

import mcopt.metal.cpu.RawMem;
import org.lwjgl.system.MemoryUtil;

/**
 * -Dmcopt.own.mesh.qrec=true (with -Dmcopt.own.compact): every solid and cutout layer is stored as one 40-byte quad record a quad
 * instead of four 16-byte compact vertices (64 bytes). terrain.metal (OWN_QREC, prepended by OwnTerrain) expands record r's
 * corner c into exactly the compact vertex it replaces wherever a solid / cutout corner is read (ownVertex, ownClip, quadCorner:
 * own_vs, the mesh-shader variants, the per-quad path, quad statistics, prefilter, face stats). Translucent stays 64 bytes a quad.
 * So quad ids (Rec.quadStart + q, the per-quad lists, quadOwner) are record ids for solid / cutout.
 *
 * Record, 10 little-endian words:
 * 0: corner selections: bits 3k..3k+2 corner k's x / y / z takes the second code; bits 12 + 2k, 13 + 2k its u / v the second;
 *    bit 20 colour mode (0: channel c = grey * T.c / 255 in integers as ARGB.multiply, alpha T.a; 1: rgb T, alpha = grey);
 *    bit 31 STUB: word 1 is the index of the quad's 64-byte copy (a quad the record can't hold; other words unused)
 * 1, 2, 3: x, y, z position codes (first | second << 16; OwnQuads' codes, exactPos table codes included)
 * 4, 5: u, v codes (first | second << 16; unorm16 as the compact vertex)
 * 6: tint T, as the compact vertex's colour int (r | g << 8 | b << 16 | a << 24)
 * 7: grey byte of corner k at bits 8k
 * 8, 9: light: corner k's lu, lv bytes at word 8 + (k >> 1), bits 16 * (k & 1)
 */
final class OwnQrec {
	static final int BYTES = 40, META = 1 << 17, STUB = 1 << 31, MODE_ALPHA = 1 << 20;
	static final boolean ON = on();

	private OwnQrec() {
	}

	private static boolean on() {
		if (!Boolean.getBoolean("mcopt.own.mesh.qrec")) return false;
		if (!Boolean.getBoolean("mcopt.own.compact")) {
			System.out.println("mcopt-own mesh qrec: OFF, needs -Dmcopt.own.compact");
			return false;
		}
		if (mcopt.metal.Log.ON) System.out.println("mcopt-own mesh qrec: ON (40-byte quad records for solid and cutout)");
		return true;
	}

	/**
	 * The record of the compact quad at q (4 x 16 bytes) at r; false if it can't hold it (the caller writes a stub). hinted: the
	 * renderer's pre-tint corner colours were grey (greys, a byte per corner) and its tint (compact colour order) is tint.
	 */
	static boolean write(long r, long q, boolean hinted, int greys, int tint) {
		int sel = 0;
		for (int a = 0; a < 3; a++) {
			int c0 = RawMem.getShort(q + 2 * a) & 0xFFFF, c1 = c0;
			for (int k = 1; k < 4; k++) {
				int c = RawMem.getShort(q + 16L * k + 2 * a) & 0xFFFF;
				if (c == c0) continue;
				if (c1 == c0) c1 = c;
				else if (c != c1) return false;
				sel |= 1 << (3 * k + a);
			}
			RawMem.putInt(r + 4 + 4 * a, c0 | c1 << 16);
		}
		for (int a = 0; a < 2; a++) {
			int c0 = RawMem.getShort(q + 12 + 2 * a) & 0xFFFF, c1 = c0;
			for (int k = 1; k < 4; k++) {
				int c = RawMem.getShort(q + 16L * k + 12 + 2 * a) & 0xFFFF;
				if (c == c0) continue;
				if (c1 == c0) c1 = c;
				else if (c != c1) return false;
				sel |= 1 << (12 + 2 * k + a);
			}
			RawMem.putInt(r + 16 + 4 * a, c0 | c1 << 16);
		}
		int col0 = RawMem.getInt(q + 8), col1 = RawMem.getInt(q + 24), col2 = RawMem.getInt(q + 40), col3 = RawMem.getInt(q + 56);
		int alpha = col0 >>> 24;
		boolean alphaUniform = col1 >>> 24 == alpha && col2 >>> 24 == alpha && col3 >>> 24 == alpha;
		int t, g;
		if (!alphaUniform) {
			// (one rgb, an alpha per corner)
			int rgb = col0 & 0xFFFFFF;
			if ((col1 & 0xFFFFFF) != rgb || (col2 & 0xFFFFFF) != rgb || (col3 & 0xFFFFFF) != rgb) return false;
			t = rgb;
			g = alpha | (col1 >>> 24) << 8 | (col2 >>> 24) << 16 | (col3 >>> 24) << 24;
			sel |= MODE_ALPHA;
		} else if (hinted && colourOk(t = tint & 0x00FFFFFF | alpha << 24, greys, col0, col1, col2, col3)) {
			g = greys;
		} else if (col0 == col1 && col0 == col2 && col0 == col3) {
			t = col0;
			g = -1;
		} else if (isGrey(col0) && isGrey(col1) && isGrey(col2) && isGrey(col3)) {
			t = 0x00FFFFFF | alpha << 24;
			g = col0 & 255 | (col1 & 255) << 8 | (col2 & 255) << 16 | (col3 & 255) << 24;
		} else {
			return false;
		}
		RawMem.putInt(r, sel);
		RawMem.putInt(r + 24, t);
		RawMem.putInt(r + 28, g);
		for (int k = 0; k < 4; k++) RawMem.putShort(r + 32 + 2 * k, RawMem.getShort(q + 16L * k + 6));
		return true;
	}

	/** A stub at r: the quad's 64 bytes are at quad index raw (fixed up when the layer is placed). */
	static void stub(long r, int raw) {
		RawMem.putInt(r, STUB);
		RawMem.putInt(r + 4, raw);
	}

	static boolean isStub(long r) {
		return (RawMem.getInt(r) & STUB) != 0;
	}

	private static boolean isGrey(int c) {
		return (c & 255) == (c >> 8 & 255) && (c & 255) == (c >> 16 & 255);
	}

	private static boolean colourOk(int t, int g, int c0, int c1, int c2, int c3) {
		return colour(t, g & 255) == c0 && colour(t, g >>> 8 & 255) == c1 && colour(t, g >>> 16 & 255) == c2 && colour(t, g >>> 24) == c3;
	}

	/** Corner colour from tint t and grey g in mode 0, as terrain.metal decodes it. */
	static int colour(int t, int g) {
		return g * (t & 255) / 255 | g * (t >>> 8 & 255) / 255 << 8 | g * (t >>> 16 & 255) / 255 << 16 | t & 0xFF000000;
	}

	/** Corner k of record r as the 16-byte compact vertex at d (terrain.metal's decode); arena: base of stub indices. */
	static void decode(long r, int k, long d, long arena) {
		int sel = RawMem.getInt(r);
		if ((sel & STUB) != 0) {
			MemoryUtil.memCopy(arena + (long) RawMem.getInt(r + 4) * OwnQuads.QUAD + 16L * k, d, 16);
			return;
		}
		for (int a = 0; a < 3; a++) {
			int w = RawMem.getInt(r + 4 + 4 * a);
			RawMem.putShort(d + 2 * a, (short) ((sel >>> (3 * k + a) & 1) != 0 ? w >>> 16 : w));
		}
		RawMem.putShort(d + 6, RawMem.getShort(r + 32 + 2 * k));
		int t = RawMem.getInt(r + 24), g = RawMem.getInt(r + 28) >>> (8 * k) & 255;
		RawMem.putInt(d + 8, (sel & MODE_ALPHA) != 0 ? t & 0xFFFFFF | g << 24 : colour(t, g));
		for (int a = 0; a < 2; a++) {
			int w = RawMem.getInt(r + 16 + 4 * a);
			RawMem.putShort(d + 12 + 2 * a, (short) ((sel >>> (12 + 2 * k + a) & 1) != 0 ? w >>> 16 : w));
		}
	}

}
