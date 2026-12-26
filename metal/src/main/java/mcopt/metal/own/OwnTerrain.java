package mcopt.metal.own;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import mcopt.metal.MetalBridge;
import mcopt.metal.cpu.RawMem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Util;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Our own near terrain (-Dmcopt.own=true, without Sodium). Vanilla's section compiler still meshes;
 * its solid and cutout layers are written straight into one shared arena by the worker that meshed them (sorted into facing
 * buckets on the way), instead of vanilla's staging copy and per-layer uber buffers. Each frame a compute pass culls every
 * compiled section on the GPU (vanilla's distance rule, the view frustum, back-facing buckets) into two instance lists, and
 * one instanced indirect draw per layer pulls the quads from the arena and shades them as vanilla's core/terrain does.
 * Translucent stays on vanilla's path for now.
 *
 * @relies com.mojang.renderpearl.api.commands.CommandEncoder.submit only from Minecraft.renderFrame: one submit a frame, so memory given up in
 *     frame F is free at frame F + FRAMES
 * @relies net.minecraft.client.renderer.LevelRenderer.executeSolid only from LevelRenderer.addMainPass: the terrain is drawn once a submit
 * @relies net.minecraft.client.renderer.extract.LevelExtractor.setLevel only from Minecraft.updateLevelInEngines: a level goes outside of
 *     drawing
 */
public final class OwnTerrain {
	/** The switch; the mixins (mcopt-metal-own.mixins.json) apply only with it and without Sodium. */
	public static final boolean FLAG = Boolean.getBoolean("mcopt.own");
	/** -Dmcopt.own.graph=true: draw only the sections vanilla's occlusion graph found visible this frame (its cave culling). */
	private static final boolean GRAPH = Boolean.getBoolean("mcopt.own.graph");
	/**
	 * -Dmcopt.own.cullList: the cull visits only the slots that hold records and whose section box passes the distance and frustum tests
	 * here (the planes 0.5 looser than the shader's, which tests every listed section again: same units, same order), not every slot.
	 */
	private static final boolean CULL_LIST = Boolean.getBoolean("mcopt.own.cullList");
	private final java.util.BitSet filled = new java.util.BitSet();
	/**
	 * -Dmcopt.own.occ=true: two-phase occlusion. Phase A draws the units visible last frame; the pass is split once, a depth
	 * pyramid is built from phase A's depth, every unit the cull passed is tested against it and the newly visible are drawn
	 * (phase B). Exact: whatever shows in the frame is drawn in one phase or the other.
	 */
	private static final boolean OCC = Boolean.getBoolean("mcopt.own.occ");
	private static final int OCC_FRAME_BYTES = 128;
	private long argsAddress;
	/** The frag variants (-Dmcopt.own.frag.*): made on first use. */
	private @Nullable OwnFrag frag;
	/** This frame's per-quad lists drawn by mesh shading (OwnFrag.QMESH). */
	private boolean quadsMesh;
	/** Extra draw kind bits for this frame's per-quad draws (-Dmcopt.own.frag.half). */
	private int quadsKind;

	static final int VERTEX_BYTES = 28, QUAD_BYTES = 4 * VERTEX_BYTES, SECTION_BYTES = 32, REC_BYTES = 32,
		// the CPU-written per-frame copies (section tables, masks, dirty lists) and deferred releases: one more than the frames in
		// flight (-Dmcopt.metal.inFlight, default 2, so 3 as before), so the CPU never rewrites a copy a frame still on the GPU reads
		FRAMES = Math.max(3, Integer.getInteger("mcopt.metal.inFlight", 2) + 1);
	/** -Dmcopt.own.run=N: quads per draw unit (instance), 1-64. */
	static final int RUN = Math.max(1, Math.min(64, Integer.getInteger("mcopt.own.run", 64)));
	/** -Dmcopt.own.compact=true: 16-byte vertices in the arena (see terrain.metal CVtx) instead of vanilla's 28. */
	static final boolean COMPACT = Boolean.getBoolean("mcopt.own.compact");
	/** -Dmcopt.own.cpuClip=true: the vertex stage gets projection x view multiplied once a frame instead of per vertex. */
	/**
	 * -Dmcopt.own.sphereFog: Sodium's spherical render distance, on our own path. The render-distance fog goes by the distance itself, not
	 * vanilla's cylinder (max of the horizontal distance and the height), and a section whose nearest point lies past its end is left out:
	 * by the visible list (FogOcclusion, with slack: that list is not rebuilt every frame) and exactly, each frame, by the cull. Changes the
	 * picture: high or deep terrain near the edge of the view fades sooner.
	 */
	public static final boolean SPHERE_FOG = Boolean.getBoolean("mcopt.own.sphereFog");
	private static final boolean CPU_CLIP = Boolean.getBoolean("mcopt.own.cpuClip");
	/** -Dmcopt.own.fat=true: the cull writes whole instances (unit + section origin, 32 B) so a vertex makes one load before its fetch. */
	private static final boolean FAT = Boolean.getBoolean("mcopt.own.fat");
	/**
	 * -Dmcopt.own.translucent=true: translucent terrain too (classic transparency only; with improved transparency it stays
	 * vanilla's): vertices in the arena in compile order, vanilla's sorted quad order (compile and every resort) beside them, and
	 * one draw a frame whose instance order is vanilla's visible sections far to near.
	 */
	public static final boolean TRANSLUCENT = Boolean.getBoolean("mcopt.own.translucent");
	/**
	 * -Dmcopt.own.rgssEarly (default true): with RGSS texture filtering, a fragment RGSS gives no weight to (its texel at least a pixel
	 * wide) takes the nearest sample alone, not the eight others too (terrain.metal sampleRGSS; exact). The idea is mcopt's PR 17.
	 * M2 Pro 3024x1756 with RGSS, four launches each: walking 560 -> 773 fps, flying 483 -> 532.
	 */
	private static final boolean RGSS_EARLY = Boolean.parseBoolean(System.getProperty("mcopt.own.rgssEarly", "true"));
	/** -Dmcopt.own.level=true: opaque terrain samples the atlas at a computed level instead of with gradients (see terrain.metal). */
	private static final boolean LEVEL = Boolean.getBoolean("mcopt.own.level");
	/**
	 * -Dmcopt.own.prepass=true: cutout's depth first (alpha-tested, no colour), then solid, then cutout's colour with depth EQUAL.
	 * Same picture as vanilla's solid-then-cutout (cutout still wins depth ties), but solid fragments behind leaves are rejected
	 * before shading, and no alpha-tested draw lands on a tile's pending opaque work.
	 */
	private static final boolean PREPASS = Boolean.getBoolean("mcopt.own.prepass");
	/**
	 * -Dmcopt.own.quads=true: occlusion per quad. The cull lists every unit it passes; phase A (pre command buffer) lists the
	 * quads visible last frame as an index list built on the GPU; the pass splits once for a depth pyramid; every listed quad is
	 * tested with its own corners and the newly visible are drawn (phase B). Exact as the unit version, finer grained.
	 */
	private static final boolean QUADS = Boolean.getBoolean("mcopt.own.quads");
	/** -Dmcopt.own.quads.coarse=N: units spanning at most N mip-0 texels skip per-quad tests in phase B (their verdict stands). */
	private static final int QUADS_COARSE = Integer.getInteger("mcopt.own.quads.coarse", 0);
	private static final boolean QUADS_UNIT_STAGGER = Boolean.getBoolean("mcopt.own.quads.unitStagger");
	private static final boolean QUADS_UNITS = Boolean.getBoolean("mcopt.own.quads.units");
	private static final boolean QUADS_LIST = Boolean.getBoolean("mcopt.own.quads.list");
	/**
	 * A copy per frame in flight of what the GPU writes each frame (the cull's arguments and lists, the per-quad lists and
	 * arguments), and per-quad phase A from the visible bits of two frames back (4 copies): frame N+1's cull and phase A then
	 * don't wait for frame N's split to finish reading or writing them (hazard-tracked buffers serialize across command buffers).
	 */
	private static final boolean RING = Boolean.getBoolean("mcopt.own.ring");
	private static final int RING_N = RING ? FRAMES : 1;
	private final long[] rArgs = new long[FRAMES], rArgsAddress = new long[FRAMES], rLists = new long[FRAMES], rTested = new long[FRAMES],
		rFat = new long[FRAMES], rQIdx = new long[FRAMES], rQArgs = new long[FRAMES], rQArgsAddress = new long[FRAMES], rVis = new long[4];
	/** Phase B tests each quad's bounds (8 bytes a quad, kept at publish) instead of reading its four arena vertices (64 bytes). */
	private static final boolean QUADS_BOX = COMPACT && Boolean.getBoolean("mcopt.own.quads.box");
	/** The per-quad path's phase A and flat test read the cull's TUnit entries (record fields + section origin) in place of index -> record -> section. */
	private static final boolean QUADS_FATT = !FAT && Boolean.getBoolean("mcopt.own.quads.fatT");
	private static final int QUAD_FRAME_BYTES = 192;
	/** Solid-section occlusion: the parameters' size (terrain.metal SolidOcc), the occluder depth's width (texels; height by aspect). */
	private static final int SOLID_BYTES = 144, SOLID_WIDTH = Integer.getInteger("mcopt.own.solidOcc.width", 320);
	private @Nullable OwnSolid solid;
	/**
	 * -Dmcopt.own.mesh.tcull=true: translucent quads facing away from the camera are left out of the drawn order on the CPU, no GPU
	 * vertex reads (OwnTerrain.tcull). Off by default.
	 */
	private static final boolean TCULL = Boolean.getBoolean("mcopt.own.mesh.tcull");
	/**
	 * -Dmcopt.own.mesh.tStatic: Sodium's static translucent sections. A section whose translucent quads all lie on one plane (one axis,
	 * one coordinate; both facings allowed, as a water surface and its underside) gets no resorts (OwnTStaticMixin): its quads don't
	 * overlap one another, and of a quad and its reverse at the same place only one faces the camera, so any order draws the same
	 * pixels. Lakes' and oceans' surface sections, flat ice, a straight row of panes. (Two quads facing the same way on the same
	 * spot would z-fight in vanilla too; vanilla's distance order picks which one shows, this keeps the last order.)
	 */
	public static final boolean TSTATIC = Boolean.getBoolean("mcopt.own.mesh.tStatic");
	/**
	 * -Dmcopt.own.mesh.tPlanes: Sodium's plane-crossing resort trigger, for a section whose translucent quads are all axis-aligned. Which
	 * of two such quads is in front from the camera depends only on which side of each one's plane the camera is (quads that
	 * don't cut through each other), so an order sorted with the camera anywhere between the same planes stays right until it
	 * crosses one: the section is resorted only then, not every time the camera steps into another block (vanilla's rule for
	 * nearby sections). Vanilla sorts by quad centres, which can order two overlapping quads differently at two points between
	 * the same planes; this keeps the order of the last crossing, so the picture can differ from vanilla's there (Sodium's
	 * picture). A section with any quad off the axes is left to vanilla.
	 */
	public static final boolean TPLANES = Boolean.getBoolean("mcopt.own.mesh.tPlanes");
	/**
	 * -Dmcopt.own.mesh.tsorted=true: every translucent order version (vanilla's sort, a resort, a tcull filter) also gets its quads
	 * copied in that order, with units of their own (meta bit 18) that the vertex stage reads directly: no order entry, no dependent
	 * read. -Dmcopt.own.mesh.thalf=true: the translucent draw with the half colour varying (as frag.half), and the far-to-near list's
	 * nearest run of sections that are faded in and wholly inside the render-distance fog start drawn lean (as frag.lean's class).
	 */
	private static final boolean TSORTED = Boolean.getBoolean("mcopt.own.mesh.tsorted"), THALF = Boolean.getBoolean("mcopt.own.mesh.thalf");
	private static final boolean TS_BUILD = TSORTED;
	/** This frame's translucent choices. */
	private boolean tSortedNow = TSORTED, tHalfNow = THALF, tLeanWarm;
	/**
	 * -Dmcopt.own.mesh.tfrustum=true: a translucent section is left out of the frame's list when the box of its translucent vertices
	 * (vanilla's own floats, taken at store, grown TFR_EPS) lies wholly outside one of the four side planes of the frustum the
	 * translucent draw itself projects with (the same projection buffer and view rotation, so FOV changes, view bobbing and hurt tilt
	 * are in it). Such a section's triangles are all clipped: no fragment, so neither the picture, the blend order of the rest nor
	 * depth changes. Vanilla lists sections by a frustum moved back to hold the camera's 8-block cube (wider than the drawn one).
	 * Off by default.
	 */
	private static final boolean TFRUSTUM = Boolean.getBoolean("mcopt.own.mesh.tfrustum");
	/** TFRUSTUM: the box's growth (blocks): far above the compact / exactPos position error and float rounding of the clip test. */
	private static final float TFR_EPS = 1.0f / 16;
	private boolean tFrNow = TFRUSTUM;
	private final float[] tFrPlanes = new float[16];
	private static final boolean TFLAT = Boolean.getBoolean("mcopt.own.mesh.tflat") && !Boolean.getBoolean("mcopt.own.fat");
	/** TCULL: a quad is left out only when the camera is this far behind its plane (blocks); nearer, it stays. */
	private static final double TCULL_EPS = 1.0 / 64;
	/** -Dmcopt.own.cullR=true: the cull a thread per record with SIMD-aggregated appends. */
	private static final boolean CULL_R = Boolean.getBoolean("mcopt.own.cullR");
	/**
	 * -Dmcopt.own.prefilter=true: the exact per-quad prefilter. Every quad of every unit the cull passes is tested on the GPU
	 * before the pass (back-facing by its winding, outside the frustum, no pixel centre in its screen box) and only the rest is
	 * drawn, from GPU-built index lists. No depth, no pass split.
	 */
	private static final boolean PREFILTER = Boolean.getBoolean("mcopt.own.prefilter");
	/** The slot of every arena quad is kept (quadOwner) whenever a quad-mode draw can run. */
	private static final boolean QUAD_OWNERS = QUADS || PREFILTER || false;
	/** Bytes of one quad in the arena. */
	static final int ARENA_QUAD = COMPACT ? 64 : QUAD_BYTES;
	private static final int CULL_FRAME_BYTES = 144, BUCKETS = 7;
	static final int DRAW_FRAME_BYTES = 80;

	private static @Nullable OwnTerrain instance;
	private static boolean failed;

	private final Object encoder;
	private final long ctx, enc, own;

	// ---- the arena: quads, written by the meshing workers ----
	private final ReentrantReadWriteLock arenaLock = new ReentrantReadWriteLock();
	private volatile long arenaBuffer, arenaAddress;
	/** While growArena copies without the lock: {start, units} of every allocation since, to copy again. */
	private volatile java.util.@Nullable Queue<long[]> growLog;
	/** Physical units reserved; logical OwnAlloc capacity still grows on its original schedule. Guarded by arenaLock. */
	private int arenaPhysicalUnits;
	private final OwnAlloc quadAlloc;
	/** One grower at a time (growArena): it prepares the new backing before taking the write lock; the others then find room. */
	private final Object growLock = new Object();

	// ---- render thread only ----
	private long recBuffer, recAddress;
	private final OwnAlloc recAlloc;
	private int slotCap;
	private long master;
	private final long[] tables = new long[FRAMES], tableAddresses = new long[FRAMES];
	/** Per frame slot: a bit per section slot, vanilla's visible sections (GRAPH). */
	private final long[] masks = new long[FRAMES], maskAddresses = new long[FRAMES];
	private final int[][] dirty = new int[FRAMES][];
	private final int[] dirtyCount = new int[FRAMES];
	private OwnMesh[] slotMesh;
	private int maxSlot = -1;
	private long lists, args, tested, fat;
	/** Visibility bit per record: last frame's (read by phase A) and this frame's (written by phase B); swapped each frame. */
	private long prevVis, curVis;
	private int visWords;
	private long quadOwner, quadOwnerAddress, qPrev, qCur, qIdx, qArgs, qArgsAddress, quadBox, quadBoxAddress;
	/**
	 * -Dmcopt.own.mesh.tieGroups: the tie-group buffer (uint words; OwnTieGroups' block layout; word 0 reserved so a Section's 0 means
	 * none) and its allocator; the per-ID S bitset (a bit per quad id, words over quadIds(the arena's capacity)). Shared, CPU-written at
	 * publish; a block or an id range is only reused after later(), so no frame in flight sees it change.
	 */
	private long grpBuffer, grpAddress, sBits, sBitsAddress;
	private @Nullable OwnAlloc grpAlloc;
	private int sBitsWords;
	/** -Dmcopt.own.mesh.tieGroups: the cross-section directory, and the installed sections whose groups aren't known. */
	private final OwnTieGroups.Dir tieDir = new OwnTieGroups.Dir(new TieLookup());
	/** The installed slot of each section position (OwnTieGroups.Dir.pack of its block origin), for the directory's overhang lookups. */
	private final java.util.HashMap<Long, Integer> tieSlots = new java.util.HashMap<>();

	/** The directory's view of the installed sections: a slot's opaque quads near world corners, decoded from the arena as the shader does. */
	private final class TieLookup implements OwnTieGroups.Lookup {
		@Override
		public int slotAt(int x, int y, int z) {
			Integer s = OwnTerrain.this.tieSlots.get(OwnTieGroups.Dir.pack(x, y, z));
			return s == null ? -1 : s;
		}

		private final double[] lo = new double[3], hi = new double[3], q = new double[12];
		private final int[] org = new int[3], raw = new int[12];

		@Override
		public int matches(int slot, double[] w, int[] e, int o, int layer) {
			OwnMesh m = slot < OwnTerrain.this.slotCap ? OwnTerrain.this.slotMesh[slot] : null;
			if (m == null || m.recStart < 0) return 0;
			long sa = OwnTerrain.this.master + (long) slot * SECTION_BYTES;
			int[] org = this.org;
			org[0] = RawMem.getInt(sa);
			org[1] = RawMem.getInt(sa + 4);
			org[2] = RawMem.getInt(sa + 8);
			double[] lo = this.lo, hi = this.hi, q = this.q;
			for (int k = 0; k < 3; k++) {
				lo[k] = Math.min(Math.min(w[k], w[3 + k]), Math.min(w[6 + k], w[9 + k])) - OwnTieGroups.TOL;
				hi[k] = Math.max(Math.max(w[k], w[3 + k]), Math.max(w[6 + k], w[9 + k])) + OwnTieGroups.TOL;
			}
			int k = 0, rb = OwnTieGroups.Dir.bucket(e, o);
			for (int r = m.recStart; r < m.recStart + m.recCount; r++) {
				long a = OwnTerrain.this.recAddress + (long) r * REC_BYTES;
				int meta = RawMem.getInt(a + 8);
				if ((meta >>> 9 & 3) > 1) continue;
				if (OwnTieGroups.X_ONLY && (meta >>> 9 & 3) == layer) continue;  // (tieClose: solid / cutout pairs only)
				int ub = meta >>> 6 & 7;
				if (rb < 6 && ub != rb && ub != 6) continue;  // (Dir.bucket: only the same facing or bucket 6 can be drawn with it)
				// (the unit's whole-block box, section-relative + 16, against the quad's box give or take TOL)
				int ulo = RawMem.getInt(a + 16), uhi = RawMem.getInt(a + 20);
				boolean overlap = true;
				for (int d = 0; d < 3 && overlap; d++) {
					int l = (ulo >>> (8 * d) & 255) - 16, h = (uhi >>> (8 * d) & 255) - 16;
					overlap = org[d] + l <= hi[d] && lo[d] <= org[d] + h;
				}
				if (!overlap) continue;
				int start = RawMem.getInt(a), count = (meta & 63) + 1;
				boolean qrec = (meta & OwnQrec.META) != 0;
				quads:
				for (int i = 0; i < count; i++) {
					int[] raw = OwnTieGroups.arenaCodesInto(this.raw, OwnTerrain.this.arenaAddress, start + i, qrec);
					// (every corner of a near quad is within TOL of one of w's: inside w's box +- TOL; most quads leave at a corner)
					for (int c = 0; c < 12; c++) {
						double v = org[c % 3] + (double) OwnPosTable.decode(raw[c]);
						if (v < lo[c % 3] || v > hi[c % 3]) continue quads;
						q[c] = v;
					}
					// (Dir.tie, certify only for identical corners)
					if (!OwnTieGroups.near(w, q)) continue;
					if (OwnTieGroups.identical(w, q) && !OwnTieGroups.Dir.candidate(OwnTieGroups.Dir.cert(e, o), OwnTieGroups.certify(raw, 0))) continue;
					k++;
				}
			}
			return k;
		}
	}
	private int tieUnknown;
	/**
	 * -Dmcopt.own.frag.tieClose: the tie components' record rings (a uint per record, shared; terrain.metal fragTiePromote; values
	 * OwnTieGroups.rings). Written at publish with
	 * the mesh's records (a released mesh's range is reused only after later(), so no frame in flight reads it).
	 */
	private long tieRing, tieRingAddress;
	/** (control, -Dmcopt.own.frag.tieCloseForce=1..5) every tieClose frame falls back for that reason: the fallback path's picture and cost. */
	private static final int TIE_FORCE = Math.min(5, Integer.getInteger("mcopt.own.frag.tieCloseForce", 0));
	private int tieRingCap;
	private int quadOwnerCap, qWords, qcap;
	private int listCap;
	private long frame;
	private final long baseMs = Util.getMillis();
	/** Releases waiting for the GPU: frame stamp and action. */
	private final ArrayDeque<Object[]> deferred = new ArrayDeque<>();
	/** Native buffers to release, queued from any thread (the arena grows on workers). */
	private final ConcurrentLinkedQueue<Long> releaseQueue = new ConcurrentLinkedQueue<>();

	private final ConcurrentLinkedQueue<Object> events = new ConcurrentLinkedQueue<>();
	private final ConcurrentHashMap<Object, OwnMesh> meshes = new ConcurrentHashMap<>();

	private record Publish(int slot, Object mesh, int x, int y, int z, long uploadedMs) {
	}

	private record Clear(int slot) {
	}

	private record Release(Object mesh) {
	}

	private record Resort(Object mesh, int permStart, int permUnits, int sortStart, int sortUnits) {
	}

	/** One compiled section's geometry in the arena: per layer (solid, cutout) its quads and draw units. */
	static final class OwnMesh {
		final @Nullable Layer[] layers = new Layer[3];
		int slot = -1, recStart = -1, recCount;
		/** Translucent: the sorted quad order (arena units), and where its units' records are. */
		int permStart = -1, permUnits, tRecStart, tRecCount;
		/** TSTATIC: every translucent quad lies on one plane, so no resort can change the picture. */
		volatile boolean tStatic;
		/** TPLANES: the translucent quads' distinct plane coordinates per axis (section-relative, ascending); null if any quad is off the axes. */
		volatile float @Nullable [][] tAxisPlanes;
		/** OwnTopo: the translucent quads' geometry for its camera orders (null: static order found, too many quads, or off). */
		volatile float @Nullable [] tGeom;
		/** OwnTopo (written on the render thread as a resort is let through): the camera, section-relative, that resort is for. */
		volatile double @Nullable [] tCam;
		/** OwnSplit: the split quads' tree (their order at every resort), its vertex memory freed; null if not split. */
		volatile OwnSplit.@Nullable Tree tTree;
		/** OwnSplit (render thread): the camera's side of each of the tree's planes at the last resort let through (a bit each). */
		long @Nullable [] tSides;
		/** TPLANES (render thread): the camera's slot between the planes per axis at the last resort allowed; null before the first. */
		int @Nullable [] tSlots;
		/** TCULL: per translucent quad (compile order) its facing bucket (OwnTerrain.facing: 0-5, 6 any) and plane coordinate. */
		byte @Nullable [] tFace;
		float @Nullable [] tPlane;
		/**
		 * TCULL's filtered version of the order: the quads not back-facing from the camera (kept in order) at arena units fPerm, its
		 * own units' records at fRec (fRecCount of them; fRec -1: list the full order; -2: every quad left out), built from order permStart fFor for slot
		 * fSlot; valid while the camera (section-relative) stays inside fBox (lo x, y, z, hi x, y, z): no quad's plane crossed.
		 */
		int fPerm = -1, fPermUnits, fRec = -1, fRecCount, fFor = -1, fSlot = -1;
		final double[] fBox = new double[6];
		/** This frame: list the filtered version (tcull's answer). */
		boolean tUse;
		/** TFRUSTUM: the translucent vertices' box, section-relative (lo x, y, z, hi x, y, z), from vanilla's floats; this frame: left out. */
		float @Nullable [] tBox;
		boolean tOut;
		/** TS_BUILD: the full order's sorted quad copy (arena units, 64 bytes a quad) and its units' records (after the order ones); the filtered version's copy and records. */
		int sortStart = -1, sortUnits, sRecStart = -1, fSort = -1, fSortUnits, fsRec = -1;
		/** When it was stored (System.nanoTime) and whether it was ever published: an unpublished mesh 10 s old is an orphan (sweepOrphans). */
		final long storedNs = System.nanoTime();
		boolean published;
		/** TFLAT: the version's kept quad count; the full and filtered versions' list entries (native ints, malloc'd) and counts. */
		int fKept;
		long eFull, eFilt;
		int eFullN, eFiltN = -1;
		/**
		 * -Dmcopt.own.mesh.tieGroups: the worker's mesh-relative identical-corner groups (OwnTieGroups.build), and where publish wrote
		 * them in the tie-group buffer (grpStart words, 0 = not written; grpWords long).
		 */
		int @Nullable [] groups;
		/** grpStart: the block (0 = no groups, OwnTieGroups.UNKNOWN = not known); grpDone: publishGroups ran for this mesh. */
		int grpStart, grpWords;
		boolean grpDone;
		/** Its cross-section edge records (OwnTieGroups.build), and its entries in the directory while installed in slot dirSlot. */
		int @Nullable [] edges, dirIds;
		int dirSlot = -1;
	}

	static final int RUN_INTS = 6;
	/** exactPos: table entries already in the arena at posTableArena. */
	private int posTableSynced;
	private long posTableArena;

	/**
	 * runs: per draw unit {first quad (from quadStart), quads, bucket, plane bound in 1/256 blocks, bounds lo, hi (whole blocks,
	 * section-relative + 16, x | y << 8 | z << 16)}.
	 */
	/** subs: -Dmcopt.own.mesh.subbox's two sub-box words per unit (OwnQuads.subboxes), or null. */
	/**
	 * qrecUnit, qrecUnits: -Dmcopt.own.mesh.qrec's arena units holding the layer as 40-byte records (quadStart is then the first
	 * record's index, 40 bytes each) and, after them, its stubs' 64-byte quads; or -1, 0 (64 bytes a quad at quadStart).
	 * raw: the layer's 64-byte quads (copyTo's order) at this quad index (qrecVerify's copy, or the vanilla-MeshData path's quads
	 * its stubs point into), else -1; rawUnits: arena units of their own to free with the layer (0: inside qrecUnits or none).
	 */
	record Layer(int quadStart, int quadCount, int[] runs, int @Nullable [] subs, int qrecUnit, int qrecUnits, int raw, int rawUnits) {
		Layer(int quadStart, int quadCount, int[] runs, int @Nullable [] subs) {
			this(quadStart, quadCount, runs, subs, -1, 0, -1, 0);
		}

		Layer(int quadStart, int quadCount, int[] runs) {
			this(quadStart, quadCount, runs, null);
		}
	}

	private OwnTerrain(Object encoder) {
		this.encoder = encoder;
		this.ctx = MetalBridge.ctx(encoder);
		this.enc = MetalBridge.enc(encoder);
		this.own = OwnNative.create(this.ctx, (SPHERE_FOG ? "#define OWN_SPHERE_FOG 1\n" : "") + (OwnPosTable.ON ? "#define OWN_EXACT_POS 1\n" : "") + (OwnQrec.ON ? "#define OWN_QREC 1\n" : "") + (RGSS_EARLY ? "" : "#define OWN_RGSS_ALL 1\n") + (TFLAT ? "#define OWN_TFLAT 1\n" : "") + (OwnFrag.EXACT_SHIFT != 2 ? "#define A1_SH " + OwnFrag.EXACT_SHIFT + "\n" : "") + resource("/mcopt/own/terrain.metal"), COMPACT, FAT, CPU_CLIP);
		// -Dmcopt.own.hizTile=true: the per-quad path's pyramid in one tiled pass for its first five levels (padded to 32 texels)
		applyNativeFlags();
		// (-Dmcopt.own.arena.initialUnits=N, measurement only: a smaller first arena, so a short run in a small world grows it through every
		// path; -Dmcopt.own.growthStats times each growth)
		int quads = Math.max(1 << 12, Integer.getInteger("mcopt.own.arena.initialUnits", OwnArenaSizing.LOGICAL_INITIAL_UNITS));
		// The reservation uses the configured distance. The server-effective distance can still be transient during join.
		int rd = Minecraft.getInstance().options.renderDistance().get();
		boolean preSizeRequested = Boolean.getBoolean("mcopt.own.arena.preSize");
		int preSizeMaxCores = Integer.getInteger("mcopt.own.arena.preSizeMaxCores", 8);
		int gpuCores = mcopt.metal.Profile.gpuCores();
		boolean preSize = OwnArenaSizing.preSizeEnabled(preSizeRequested, gpuCores, preSizeMaxCores);
		int reserve = OwnArenaSizing.reserveUnits(preSize, rd, COMPACT);
		this.arenaPhysicalUnits = Math.max(reserve == OwnArenaSizing.LOGICAL_INITIAL_UNITS ? quads : Math.max(quads, reserve), OwnArenaSizing.remembered(ARENA_QUAD));
		this.arenaBuffer = OwnNative.buffer(this.ctx, (long) this.arenaPhysicalUnits * ARENA_QUAD, true);
		if (preSizeRequested && mcopt.metal.Log.ON) System.out.println("mcopt-own arena preSize: " + (preSize ? "on" : "off") + " gpuCores=" + gpuCores + " maxGpuCores=" + preSizeMaxCores
			+ " rd=" + rd + " effectiveRd=" + Minecraft.getInstance().options.getEffectiveRenderDistance()
			+ " physicalMiB=" + (long) this.arenaPhysicalUnits * ARENA_QUAD / (1 << 20) + " logicalMiB=" + (long) quads * ARENA_QUAD / (1 << 20));
		this.arenaAddress = OwnNative.contents(this.arenaBuffer);
		this.quadAlloc = new OwnAlloc(quads);
		if (OwnPosTable.ON && this.quadAlloc.alloc(OwnPosTable.UNITS) != 0) throw new IllegalStateException("exactPos: the position table must be the arena's first units");
		int recs = OwnArenaSizing.records(OwnArenaSizing.FIRST_RECORDS);
		this.recBuffer = OwnNative.buffer(this.ctx, (long) recs * REC_BYTES, true);
		this.recAddress = OwnNative.contents(this.recBuffer);
		this.recAlloc = new OwnAlloc(recs);
		this.slotCap = 0;
		this.slotMesh = new OwnMesh[0];
		this.growSlots(1 << 14);
		this.listCap = 0;
		this.firstLists = OwnArenaSizing.records(1 << 15);
		this.growLists(this.firstLists);
		for (int i = 0; i < RING_N; i++) {
			this.rArgs[i] = OwnNative.buffer(this.ctx, 128, 2);
			this.rArgsAddress[i] = OwnNative.contents(this.rArgs[i]);
		}
		this.growVis(recs);
		this.pickRing();
		for (int i = 0; i < FRAMES; i++) this.dirty[i] = new int[256];
		if (mcopt.metal.Log.ON) System.out.println("mcopt-own: near terrain on (arena " + (long) this.arenaPhysicalUnits * ARENA_QUAD / (1 << 20) + " MB" + (COMPACT ? ", compact vertices" : "") + ")");
	}

	private static String resource(String path) {
		try (InputStream in = OwnTerrain.class.getResourceAsStream(path)) {
			if (in == null) throw new IllegalStateException("missing " + path);
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Render thread, at the top of the level's frame: creates the renderer the first time (null when not on Metal). */
	public static @Nullable OwnTerrain init() {
		if (instance != null || failed) return instance;
		try {
			Object encoder = MetalBridge.encoder(((FrontendCommandEncoder) RenderSystem.getDevice().createCommandEncoder()).backend());
			if (encoder == null) {
				failed = true;
				System.out.println("mcopt-own: not on the Metal backend, off");
				return null;
			}
			instance = new OwnTerrain(encoder);
		} catch (RuntimeException e) {
			failed = true;
			System.out.println("mcopt-own: off: " + e);
			e.printStackTrace();
		}
		return instance;
	}

	public static @Nullable OwnTerrain get() {
		return instance;
	}

	/** AnimCopy's compute copy: the native state (its library and pipelines) and the backend encoder. */
	long ownHandle() {
		return this.own;
	}

	long encHandle() {
		return this.enc;
	}

	public static boolean takes(ChunkSectionLayer layer) {
		if (instance == null) return false;
		if (layer != ChunkSectionLayer.TRANSLUCENT) return true;
		// The option itself, not the frame's render state : the option is set before its allChanged() rebuild is
		// scheduled, the render state follows a frame later, so a section compiled in between would land in a store not drawn.
		// With improved transparency vanilla keeps translucent terrain (its OIT draws it).
		return TRANSLUCENT && !Minecraft.getInstance().options.improvedTransparency().get();
	}

	// ---- any thread: the section compiler's results and the sections' lifecycle ----

	/** A meshing worker's solid or cutout layer: into the arena, sorted into facing buckets. vertices: vanilla's BLOCK vertices. */
	public void store(Object mesh, ChunkSectionLayer layer, ByteBuffer vertices) {
		int bytes = vertices.remaining(), n = bytes / QUAD_BYTES;
		long src = MemoryUtil.memAddress(vertices);
		byte[] bucket = new byte[n];
		float[] plane = new float[n];
		int[] counts = new int[BUCKETS];
		for (int q = 0; q < n; q++) {
			long a = src + (long) q * QUAD_BYTES;
			int b = facing(a, plane, q);
			bucket[q] = (byte) b;
			counts[b]++;
		}
		int[] order = new int[n], at = new int[BUCKETS];
		for (int b = 1; b < BUCKETS; b++) at[b] = at[b - 1] + counts[b - 1];
		int[] firsts = at.clone();
		for (int q = 0; q < n; q++) order[at[bucket[q]]++] = q;
		int start = this.allocLocked(n);
		try {
			long dst = this.arenaAddress + (long) start * ARENA_QUAD;
			if (COMPACT) {
				for (int i = 0; i < n; i++) {
					long qs = src + (long) order[i] * QUAD_BYTES, qd = dst + (long) i * ARENA_QUAD;
					for (int v = 0; v < 4; v++) compact(qs + (long) v * VERTEX_BYTES, qd + v * 16L);
				}
			} else {
				for (int i = 0; i < n; i++) MemoryUtil.memCopy(src + (long) order[i] * QUAD_BYTES, dst + (long) i * QUAD_BYTES, QUAD_BYTES);
			}
		} finally {
			this.arenaLock.readLock().unlock();
		}
		int runCount = 0;
		for (int b = 0; b < BUCKETS; b++) runCount += (counts[b] + RUN - 1) / RUN;
		int[] runs = new int[runCount * RUN_INTS];
		int r = 0;
		for (int b = 0; b < BUCKETS; b++) {
			for (int first = firsts[b], end = firsts[b] + counts[b]; first < end; first += RUN) {
				int c = Math.min(RUN, end - first);
				float bound = (b & 1) == 0 ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
				for (int i = first; i < first + c; i++) bound = (b & 1) == 0 ? Math.min(bound, plane[order[i]]) : Math.max(bound, plane[order[i]]);
				int fixed = b == 6 ? 0 : (b & 1) == 0 ? (int) Math.floor(bound * 256) : (int) Math.ceil(bound * 256);
				float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX, maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
				for (int i = first; i < first + c; i++) {
					long qa = src + (long) order[i] * QUAD_BYTES;
					for (int v = 0; v < 4; v++) {
						long va = qa + (long) v * VERTEX_BYTES;
						float x = RawMem.getFloat(va), y = RawMem.getFloat(va + 4), z = RawMem.getFloat(va + 8);
						minX = Math.min(minX, x);
						minY = Math.min(minY, y);
						minZ = Math.min(minZ, z);
						maxX = Math.max(maxX, x);
						maxY = Math.max(maxY, y);
						maxZ = Math.max(maxZ, z);
					}
				}
				runs[r++] = first;
				runs[r++] = c;
				runs[r++] = b;
				runs[r++] = fixed;
				runs[r++] = box(minX, true) | box(minY, true) << 8 | box(minZ, true) << 16;
				runs[r++] = box(maxX, false) | box(maxY, false) << 8 | box(maxZ, false) << 16;
			}
		}
		Layer stored = new Layer(start, n, runs);
		if (OwnQrec.ON && COMPACT && n > 0) {
			// -Dmcopt.own.mesh.qrec: solid / cutout are records everywhere (one quad id space); this layer's 64-byte quads stay as its
			// stubs' copies (no renderer hint here: uniform / grey colours become records, the rest stubs)
			int recUnits = (int) (((long) n * OwnQrec.BYTES + ARENA_QUAD - 1) / ARENA_QUAD) + 4;
			int unit = this.allocLocked(recUnits);
			int aligned = (unit + 4) / 5 * 5;
			try {
				long r0 = this.arenaAddress + (long) aligned * ARENA_QUAD, q0 = this.arenaAddress + (long) start * ARENA_QUAD;
				for (int i = 0; i < n; i++) {
					long rec = r0 + (long) i * OwnQrec.BYTES;
					if (!OwnQrec.write(rec, q0 + (long) i * ARENA_QUAD, false, 0, 0)) OwnQrec.stub(rec, start + i);
				}
			} finally {
				this.arenaLock.readLock().unlock();
			}
			stored = new Layer(aligned / 5 * 8, n, runs, null, unit, recUnits, start, n);
		}
		this.meshes.computeIfAbsent(mesh, k -> new OwnMesh()).layers[layer == ChunkSectionLayer.SOLID ? 0 : 1] = stored;
	}

	/**
	 * -Dmcopt.own.mesh: a worker's solid or cutout layer from our own mesher (OwnQuads), already compact and bucketed: one copy
	 * into the arena. Same bytes and draw units as store() makes of vanilla's vertices for the same quads.
	 */
	public void storeQuads(Object mesh, ChunkSectionLayer layer, OwnQuads.Layer quads) {
		int n = quads.total();
		int start, qrecUnit = -1, qrecUnits = 0, raw = -1;
		if (OwnQrec.ON && n > 0) {
			// -Dmcopt.own.mesh.qrec: 40-byte records from a unit that is a multiple of 5 (320 bytes = 8 records), so the first
			// record's index is whole (4 units of slack for that); then the stubs' 64-byte quads
			int recUnits = (int) (((long) n * OwnQrec.BYTES + ARENA_QUAD - 1) / ARENA_QUAD);
			int rawCount = quads.stubs();
			qrecUnits = recUnits + 4 + rawCount;
			qrecUnit = this.allocLocked(qrecUnits);
			int aligned = (qrecUnit + 4) / 5 * 5;
			start = aligned / 5 * 8;
			int rawAt = aligned + recUnits;
			try {
				quads.copyRecsTo(this.arenaAddress + (long) aligned * ARENA_QUAD, raw, this.arenaAddress + (long) rawAt * ARENA_QUAD, rawAt, this.arenaAddress);
			} finally {
				this.arenaLock.readLock().unlock();
			}
		} else {
			start = this.allocLocked(n);
			try {
				quads.copyTo(this.arenaAddress + (long) start * ARENA_QUAD);
			} finally {
				this.arenaLock.readLock().unlock();
			}
		}
		int[] runs = quads.runs(RUN), subs = null;
		if (OwnQuads.SUBBOX) {
			int[][] boxes = quads.arenaBoxes();
			subs = OwnQuads.subboxes(runs, boxes[0], boxes[1], null);
		}
		this.meshes.computeIfAbsent(mesh, k -> new OwnMesh()).layers[layer == ChunkSectionLayer.SOLID ? 0 : 1] = new Layer(start, n, runs, subs, qrecUnit, qrecUnits, raw, 0);
	}

	/** -Dmcopt.own.mesh.tieGroups: a worker's groups for mesh (OwnTieGroups.build; null: none), published with it. */
	public void storeTieGroups(Object mesh, OwnTieGroups.@Nullable Result r) {
		if (!OwnTieGroups.ON || r == null) return;
		OwnMesh m = this.meshes.computeIfAbsent(mesh, k -> new OwnMesh());
		m.groups = r.groups();
		m.edges = r.edges();
	}

	/** One of vanilla's BLOCK vertices at s as the compact vertex at d (terrain.metal CVtx). */
	static void compact(long s, long d) {
		RawMem.putShort(d, (short) fixed(RawMem.getFloat(s)));
		RawMem.putShort(d + 2, (short) fixed(RawMem.getFloat(s + 4)));
		RawMem.putShort(d + 4, (short) fixed(RawMem.getFloat(s + 8)));
		RawMem.putByte(d + 6, (byte) Math.max(0, Math.min(255, RawMem.getShort(s + 24))));
		RawMem.putByte(d + 7, (byte) Math.max(0, Math.min(255, RawMem.getShort(s + 26))));
		RawMem.putInt(d + 8, RawMem.getInt(s + 12));
		RawMem.putShort(d + 12, (short) Math.max(0, Math.min(65535, Math.round(RawMem.getFloat(s + 16) * 65536f))));
		RawMem.putShort(d + 14, (short) Math.max(0, Math.min(65535, Math.round(RawMem.getFloat(s + 20) * 65536f))));
	}

	private static int fixed(float p) {
		if (OwnPosTable.ON) return OwnPosTable.encode(p);  // (-Dmcopt.own.mesh.exactPos: off-grid coordinates by table code)
		return Math.max(0, Math.min(65535, Math.round((p + 8f) * 2048f)));
	}

	/** A bound coordinate in whole blocks, section-relative + 16, rounded outwards, clamped to a byte. */
	static int box(float v, boolean low) {
		int b = (low ? (int) Math.floor(v) : (int) Math.ceil(v)) + 16;
		return Math.max(0, Math.min(255, b));
	}

	/**
	 * The facing bucket of the quad at a (0 +X, 1 -X, 2 +Y, 3 -Y, 4 +Z, 5 -Z: all four corners on one axis plane, wound to face
	 * that way; else 6) and its plane coordinate (section-relative) in plane[q]. The winding decides it, as for the rasterizer's
	 * back-face cull: a quad in a + bucket can only be front-facing from the + side of its plane.
	 */
	static int facing(long a, float[] plane, int q) {
		float x0 = RawMem.getFloat(a), y0 = RawMem.getFloat(a + 4), z0 = RawMem.getFloat(a + 8);
		float x1 = RawMem.getFloat(a + VERTEX_BYTES), y1 = RawMem.getFloat(a + VERTEX_BYTES + 4), z1 = RawMem.getFloat(a + VERTEX_BYTES + 8);
		float x2 = RawMem.getFloat(a + 2 * VERTEX_BYTES), y2 = RawMem.getFloat(a + 2 * VERTEX_BYTES + 4), z2 = RawMem.getFloat(a + 2 * VERTEX_BYTES + 8);
		float x3 = RawMem.getFloat(a + 3 * VERTEX_BYTES), y3 = RawMem.getFloat(a + 3 * VERTEX_BYTES + 4), z3 = RawMem.getFloat(a + 3 * VERTEX_BYTES + 8);
		float ux = x1 - x0, uy = y1 - y0, uz = z1 - z0, vx = x2 - x0, vy = y2 - y0, vz = z2 - z0;
		float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
		// the second triangle (2, 3, 0) must agree: a bent or folded quad goes to the any-facing bucket
		float wx = x3 - x2, wy = y3 - y2, wz = z3 - z2, tx = x0 - x2, ty = y0 - y2, tz = z0 - z2;
		float mx = wy * tz - wz * ty, my = wz * tx - wx * tz, mz = wx * ty - wy * tx;
		if (x0 == x1 && x1 == x2 && x2 == x3 && ny == 0 && nz == 0 && my == 0 && mz == 0 && nx != 0 && Math.signum(nx) == Math.signum(mx)) {
			plane[q] = x0;
			return nx > 0 ? 0 : 1;
		}
		if (y0 == y1 && y1 == y2 && y2 == y3 && nx == 0 && nz == 0 && mx == 0 && mz == 0 && ny != 0 && Math.signum(ny) == Math.signum(my)) {
			plane[q] = y0;
			return ny > 0 ? 2 : 3;
		}
		if (z0 == z1 && z1 == z2 && z2 == z3 && nx == 0 && ny == 0 && mx == 0 && my == 0 && nz != 0 && Math.signum(nz) == Math.signum(mz)) {
			plane[q] = z0;
			return nz > 0 ? 4 : 5;
		}
		plane[q] = 0;
		return 6;
	}

	/** n arena units; the arena's read lock is held on return (the caller writes, then unlocks). */
	private int allocLocked(int n) {
		while (true) {
			this.arenaLock.readLock().lock();
			int start;
			synchronized (this.quadAlloc) {
				start = this.quadAlloc.alloc(n);
				if (arenaLow(this.quadAlloc) && !this.growing) {
					this.growing = true;
					ARENA_GROWER.execute(() -> this.growArena(0));
				}
			}
			if (start >= 0) {
				java.util.Queue<long[]> log = this.growLog;
				if (log != null) log.add(new long[] {start, n});
				return start;
			}
			this.arenaLock.readLock().unlock();
			this.growArena(n);
		}
	}

	/** Under an eighth of the arena free: grown in the background from here on, so that no mesh, and not the render thread, waits for it. */
	private static boolean arenaLow(OwnAlloc a) {
		return a.used() > a.capacity() / 8L * 7 && a.capacity() * 2L * ARENA_QUAD <= 2L << 30;
	}

	private static final java.util.concurrent.ExecutorService ARENA_GROWER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "mcopt-arena");
		t.setDaemon(true);
		return t;
	});
	/** An ARENA_GROWER task is queued or running. Guarded by quadAlloc. */
	private boolean growing;

	/** Units of the arena holding a quad order of n quads (u32 each). */
	private static int permUnits(int n) {
		return Math.max(1, (n * 4 + ARENA_QUAD - 1) / ARENA_QUAD);
	}

	/** Vanilla's sorted index buffer (6 indices a quad, the quad's first vertex first) as a quad order into the arena at unit start. */
	private void writeOrder(ByteBuffer indices, int n, int start) {
		int bytes = indices.remaining(), size = bytes / (n * 6);
		long src = MemoryUtil.memAddress(indices), dst = this.arenaAddress + (long) start * ARENA_QUAD;
		for (int q = 0; q < n; q++) {
			int first = size == 2 ? Short.toUnsignedInt(RawMem.getShort(src + q * 12L)) : RawMem.getInt(src + q * 24L);
			RawMem.putInt(dst + q * 4L, first >> 2);
		}
	}

	/** A meshing worker's translucent layer: vertices in compile order, and the compile's sorted quad order. */
	public void storeTranslucent(Object mesh, ByteBuffer vertices, ByteBuffer indices) {
		this.storeTranslucent(mesh, vertices, indices, Double.NaN, 0, 0);
	}

	/** As storeTranslucent, with the camera (section-relative; x NaN: unknown) OwnTopo's order is for when no static one exists. */
	public void storeTranslucent(Object mesh, ByteBuffer vertices, ByteBuffer indices, double camX, double camY, double camZ) {
		int n = vertices.remaining() / QUAD_BYTES;
		long src = MemoryUtil.memAddress(vertices);
		// OwnTopo / OwnSplit before any arena lock is taken (pairs, a tree)
		float[] topo = OwnTopo.ON || OwnSplit.ON ? OwnTopo.geometry(src, n) : null;
		int[] order = null;
		boolean topoStatic = false;
		OwnSplit.Tree tree = null;
		if (topo != null) {
			int[] rank = rank(indices, n);
			if (OwnTopo.ON) order = OwnTopo.staticOrder(topo, n, rank);
			topoStatic = order != null;
			if (order == null && OwnSplit.ON) {
				// no order right from everywhere: the quads cut into a tree (new quads, the tree's order from now on, vanilla's unused)
				tree = OwnSplit.build(src, n, topo);
				if (tree != null) {
					src = tree.vertices;
					n = tree.n;
					boolean known = !Double.isNaN(camX);
					order = tree.order(known ? (float) camX : 8, known ? (float) camY : 64, known ? (float) camZ : 8);
				}
			}
			if (order == null && OwnTopo.ON && !Double.isNaN(camX)) order = OwnTopo.dynamicOrder(topo, n, rank, (float) camX, (float) camY, (float) camZ);
		}
		try {
			this.storeTranslucentQuads(mesh, src, n, indices, order, topo, topoStatic, tree);
		} finally {
			if (tree != null) tree.free();
		}
	}

	/** storeTranslucent's arena part: n quads of BLOCK vertices at src, in order (null: vanilla's indices). */
	private void storeTranslucentQuads(Object mesh, long src, int n, ByteBuffer indices, int @Nullable [] order, float @Nullable [] topo, boolean topoStatic,
		OwnSplit.@Nullable Tree tree) {
		int start = this.allocLocked(n);
		try {
			long dst = this.arenaAddress + (long) start * ARENA_QUAD;
			if (COMPACT) {
				for (int q = 0; q < n; q++) for (int v = 0; v < 4; v++) compact(src + (long) q * QUAD_BYTES + (long) v * VERTEX_BYTES, dst + (long) q * ARENA_QUAD + v * 16L);
			} else {
				MemoryUtil.memCopy(src, dst, (long) n * QUAD_BYTES);
			}
		} finally {
			this.arenaLock.readLock().unlock();
		}
		int units = permUnits(n), perm = this.allocLocked(units);
		try {
			if (order != null) this.writeOrder(order, perm);
			else this.writeOrder(indices, n, perm);
		} finally {
			this.arenaLock.readLock().unlock();
		}
		OwnMesh m = this.meshes.computeIfAbsent(mesh, k -> new OwnMesh());
		m.layers[2] = new Layer(start, n, new int[0]);
		m.tGeom = OwnTopo.ON && tree == null && topo != null && !topoStatic && n <= OwnTopo.DYNAMIC_MAX ? topo : null;
		m.tTree = tree;
		if (TFRUSTUM) {
			float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
			for (int v = 0, nv = n * 4; v < nv; v++) {
				long a = src + (long) v * VERTEX_BYTES;
				for (int c = 0; c < 3; c++) {
					float x = RawMem.getFloat(a + 4L * c);
					if (x < box[c]) box[c] = x;
					if (x > box[3 + c]) box[3 + c] = x;
				}
			}
			m.tBox = box;
		}
		m.permStart = perm;
		m.permUnits = units;
		if (TS_BUILD) {
			m.sortStart = this.sortedCopy(start, perm, n);
			m.sortUnits = n;
		}
		if (TCULL || TSTATIC || TPLANES) {
			// (the quads' facing and plane from vanilla's floats, as the opaque buckets: the winding of both triangles decides)
			byte[] face = new byte[n];
			float[] plane = new float[n];
			for (int q = 0; q < n; q++) face[q] = (byte) facing(src + (long) q * QUAD_BYTES, plane, q);
			if (TCULL) {
				m.tPlane = plane;
				m.tFace = face;
			}
			if (TSTATIC) m.tStatic = onePlane(face, plane, n);
			if (TPLANES && tree == null) m.tAxisPlanes = axisPlanes(face, plane, n);
		}
		if (topoStatic) m.tStatic = true;  // (OwnTopo: an order right from anywhere was written)
	}

	/** Vanilla's sorted index buffer as each quad's place in that order. */
	private static int[] rank(ByteBuffer indices, int n) {
		int bytes = indices.remaining(), size = bytes / (n * 6);
		long src = MemoryUtil.memAddress(indices);
		int[] rank = new int[n];
		for (int q = 0; q < n; q++) {
			int first = size == 2 ? Short.toUnsignedInt(RawMem.getShort(src + q * 12L)) : RawMem.getInt(src + q * 24L);
			rank[first >> 2] = q;
		}
		return rank;
	}

	/** A quad order (back to front) into the arena at unit start. */
	private void writeOrder(int[] order, int start) {
		long dst = this.arenaAddress + (long) start * ARENA_QUAD;
		for (int q = 0; q < order.length; q++) RawMem.putInt(dst + q * 4L, order[q]);
	}

	/** Per axis the distinct planes of n quads, ascending; null if a quad is off the axes. */
	private static float @Nullable [][] axisPlanes(byte[] face, float[] plane, int n) {
		float[][] out = new float[3][];
		int[] count = new int[3];
		for (int a = 0; a < 3; a++) out[a] = new float[Math.min(n, 8)];
		for (int q = 0; q < n; q++) {
			if (face[q] == 6) return null;
			int a = face[q] >> 1;
			float[] arr = out[a];
			int c = count[a];
			if (java.util.Arrays.binarySearch(arr, 0, c, plane[q]) >= 0) continue;
			if (c == arr.length) out[a] = arr = java.util.Arrays.copyOf(arr, c * 2);
			int at = -java.util.Arrays.binarySearch(arr, 0, c, plane[q]) - 1;
			System.arraycopy(arr, at, arr, at + 1, c - at);
			arr[at] = plane[q];
			count[a] = c + 1;
		}
		for (int a = 0; a < 3; a++) out[a] = java.util.Arrays.copyOf(out[a], count[a]);
		return out;
	}

	/** n quads (facing bucket, plane) all on one plane: one axis (a bucket and its reverse), one coordinate. */
	private static boolean onePlane(byte[] face, float[] plane, int n) {
		if (n == 0 || face[0] == 6) return false;
		int axis = face[0] >> 1;
		float at = plane[0];
		for (int q = 1; q < n; q++) {
			if (face[q] == 6 || face[q] >> 1 != axis || plane[q] != at) return false;
		}
		return true;
	}

	/**
	 * Render thread (OwnTStaticMixin), as vanilla is about to resort mesh: whether that can be skipped. TSTATIC: the quads lie on one
	 * plane. TPLANES: the camera (section-relative x, y, z) is between the same planes as at the last resort let through (that one
	 * is recorded here).
	 */
	public boolean resortNeedless(Object mesh, double x, double y, double z) {
		OwnMesh m = this.meshes.get(mesh);
		if (m == null) return false;
		if (m.tStatic) return true;
		OwnSplit.Tree tree = m.tTree;
		if (tree != null) {
			// OwnSplit: the tree's order changes only where the camera crosses one of its planes
			float[] pl = tree.planes;
			int count = pl.length / 4;
			long[] sides = new long[Math.max(1, (count + 63) >>> 6)];
			for (int i = 0; i < count; i++) if (pl[i * 4] * x + pl[i * 4 + 1] * y + pl[i * 4 + 2] * z - pl[i * 4 + 3] >= 0) sides[i >>> 6] |= 1L << i;
			if (java.util.Arrays.equals(sides, m.tSides)) return true;
			m.tSides = sides;
			m.tCam = new double[] {x, y, z};
			return false;
		}
		float[][] planes = m.tAxisPlanes;
		if (planes != null) {
			int sx = slot(planes[0], x), sy = slot(planes[1], y), sz = slot(planes[2], z);
			int[] last = m.tSlots;
			if (last != null && last[0] == sx && last[1] == sy && last[2] == sz) return true;
			m.tSlots = new int[] {sx, sy, sz};
		}
		if (m.tGeom != null) m.tCam = new double[] {x, y, z};  // (OwnTopo orders the resort for this camera)
		return false;
	}

	/** How many of the ascending planes lie below c. */
	private static int slot(float[] planes, double c) {
		int lo = 0, hi = planes.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (planes[mid] < c) lo = mid + 1;
			else hi = mid;
		}
		return lo;
	}

	/** A resort of a translucent layer (vanilla's ResortTransparencyTask): the new quad order replaces the old one. */
	public void resorted(Object mesh, ByteBuffer indices) {
		OwnMesh m = this.meshes.get(mesh);
		Layer l = m == null ? null : m.layers[2];
		if (l == null) return;
		// OwnTopo: the camera order of the quads, else vanilla's (before the arena lock: O(n^2))
		float[] g = m.tGeom;
		double[] cam = m.tCam;
		OwnSplit.Tree tree = m.tTree;
		int[] order;
		if (tree != null) {
			// (vanilla's order is for the quads before the split: the tree's, for the camera this resort was let through for)
			order = cam == null ? tree.order(8, 64, 8) : tree.order((float) cam[0], (float) cam[1], (float) cam[2]);
		} else {
			order = g == null || cam == null ? null
				: OwnTopo.dynamicOrder(g, l.quadCount, rank(indices, l.quadCount), (float) cam[0], (float) cam[1], (float) cam[2]);
		}
		int units = permUnits(l.quadCount), perm = this.allocLocked(units);
		try {
			if (order != null) this.writeOrder(order, perm);
			else this.writeOrder(indices, l.quadCount, perm);
		} finally {
			this.arenaLock.readLock().unlock();
		}
		int sort = TS_BUILD ? this.sortedCopy(l.quadStart, perm, l.quadCount) : -1;
		this.events.add(new Resort(mesh, perm, units, sort, sort < 0 ? 0 : l.quadCount));
	}

	private void resort(Resort r) {
		OwnMesh m = this.meshes.get(r.mesh);
		if (m == null) {
			this.freeUnitsLater(r.permStart, r.permUnits);
			if (r.sortStart >= 0) this.freeUnitsLater(r.sortStart, r.sortUnits);
			return;
		}
		int oldStart = m.permStart, oldUnits = m.permUnits;
		m.permStart = r.permStart;
		m.permUnits = r.permUnits;
		if (r.sortStart >= 0) {
			int oldSort = m.sortStart, oldSortUnits = m.sortUnits;
			m.sortStart = r.sortStart;
			m.sortUnits = r.sortUnits;
			if (m.sRecStart >= 0) {
				long a = this.recAddress + (long) m.sRecStart * REC_BYTES;
				for (int i = 0; i < m.tRecCount; i++) RawMem.putInt(a + (long) i * REC_BYTES, m.sortStart + i * RUN);
			}
			if (oldSort >= 0) this.freeUnitsLater(oldSort, Math.max(1, oldSortUnits));
		}
		if (m.recStart >= 0) {
			long a = this.recAddress + (long) m.tRecStart * REC_BYTES;
			for (int i = 0; i < m.tRecCount; i++) RawMem.putInt(a + (long) i * REC_BYTES, m.permStart * (ARENA_QUAD / 4) + i * RUN);
		}
		if (oldStart >= 0) this.freeUnitsLater(oldStart, oldUnits);
	}

	private void freeUnitsLater(int start, int units) {
		this.later(() -> {
			synchronized (this.quadAlloc) {
				this.quadAlloc.free(start, units);
			}
		});
	}

	/**
	 * Grows the arena to fit need more units (0: ahead of need, when arenaLow). A growth past the physical reservation copies the arena
	 * into a new buffer. The meshing workers storing quads and the render thread (beginFrame0's exactPos sync, then the commit of the first frame that draws from the new
	 * buffer) must not wait for that, so this thread makes the new buffer's pages, has them wired for the GPU and copies without the
	 * write lock: every write to the arena goes to units its writer just allocated (allocLocked, which logs them meanwhile), or is the
	 * exactPos table, written whole again at a new address. Under the lock only the logged units are copied again. Same contents.
	 */
	private void growArena(int need) {
		try {
			this.growArena0(need);
		} finally {
			if (need == 0) {
				synchronized (this.quadAlloc) {
					this.growing = false;
				}
			}
		}
	}

	private void growArena0(int need) {
		synchronized (this.growLock) {
			int cap, physical;
			synchronized (this.quadAlloc) {
				if (this.fits(need)) return;  // someone grew it already
				cap = this.quadAlloc.capacity();
			}
			this.arenaLock.readLock().lock();
			try {
				physical = this.arenaPhysicalUnits;
			} finally {
				this.arenaLock.readLock().unlock();
			}
			long newCap = Math.max((long) cap * 2, (long) cap + need * 2L);
			if (newCap * ARENA_QUAD > (3L << 30)) throw new IllegalStateException("mcopt-own: arena over 3 GB");
			long prepared = 0;
			if (newCap > physical) {
				prepared = OwnNative.mappedBuffer(this.ctx, newCap * ARENA_QUAD, need == 0 ? 500 : 0);
				this.arenaLock.writeLock().lock();  // (every writer that allocated before the log is done)
				this.growLog = new java.util.concurrent.ConcurrentLinkedQueue<>();
				this.arenaLock.writeLock().unlock();
				MemoryUtil.memCopy(this.arenaAddress, OwnNative.contents(prepared), (long) cap * ARENA_QUAD);
			}
			this.arenaLock.writeLock().lock();
			try {
				synchronized (this.quadAlloc) {
					if (need > 0 && this.fits(need)) return;  // (room after all: units freed meanwhile)
					if (this.quadAlloc.capacity() != cap) return;  // (only a grower changes it, and growers hold growLock: not expected)
				}
				if (newCap <= this.arenaPhysicalUnits) {
					// Same logical free-tail extension and indices as ordinary growth, but the backing store already fits.
					synchronized (this.quadAlloc) {
						this.quadAlloc.grow((int) newCap);
					}
					return;
				}
				long buffer = prepared;  // (made above: only a grower or renewArena, which hold growLock, change arenaPhysicalUnits or the arena)
				prepared = 0;
				long address = OwnNative.contents(buffer);
				for (long[] w : this.growLog) MemoryUtil.memCopy(this.arenaAddress + w[0] * ARENA_QUAD, address + w[0] * ARENA_QUAD, w[1] * ARENA_QUAD);
				this.releaseQueue.add(this.arenaBuffer);
				this.arenaAddress = address;
				this.arenaBuffer = buffer;
				this.arenaPhysicalUnits = (int) newCap;
				synchronized (this.quadAlloc) {
					this.quadAlloc.grow((int) newCap);
				}
				if (mcopt.metal.Log.ON) System.out.println("mcopt-own: arena grown to " + newCap * ARENA_QUAD / (1 << 20) + " MB");
			} finally {
				this.growLog = null;
				this.arenaLock.writeLock().unlock();
				if (prepared != 0) OwnNative.release(prepared);  // (never bound: released at once)
			}
		}
	}

	/** Whether need more units fit (0: whether there is still an eighth free). quadAlloc's monitor held. */
	private boolean fits(int need) {
		if (need == 0) return !arenaLow(this.quadAlloc);
		int s = this.quadAlloc.alloc(need);
		if (s >= 0) this.quadAlloc.free(s, need);
		return s >= 0;
	}

	/** A section's mesh became m (RenderSection.setSectionMesh). */
	public void published(int slot, Object mesh, int x, int y, int z, long uploadedMs) {
		this.events.add(new Publish(slot, mesh, x, y, z, uploadedMs));
	}

	/** A section lost its mesh (RenderSection.reset). */
	public void cleared(int slot) {
		this.events.add(new Clear(slot));
	}

	/** A mesh is gone (RenderSection.releaseSectionMesh). */
	public void released(Object mesh) {
		if (this.meshes.containsKey(mesh)) this.events.add(new Release(mesh));
	}

	/**
	 * The section dispatcher is gone (new level, reload): forget every section, now. Its releases used to be queued until our next
	 * frame, and the title and loading screens draw none, so each new world stored its sections into an arena still holding the whole
	 * previous world (the arena only grows: with tsorted's copies the overlap took it a doubling further, kept across worlds). This
	 * runs between frames (the dispatcher is disposed outside the render): once the GPU has finished every submitted frame nothing can
	 * read the old units, so the pending events, every mesh's release and all deferred frees are applied here.
	 */
	public void disposeAll() {
		long usedBefore, capBefore;
		synchronized (this.quadAlloc) {
			usedBefore = this.quadAlloc.used();
			capBefore = this.quadAlloc.capacity();
			OwnArenaSizing.used(this.quadAlloc.takePeak());
		}
		OwnArenaSizing.usedRecords(this.recAlloc.takePeak());
		this.endAhead();
		int meshesBefore = this.meshes.size();
		MetalBridge.waitIdle(this.encoder);
		this.processEvents();
		for (Object m : new java.util.ArrayList<>(this.meshes.keySet())) this.release(m);
		this.runDeferredNow();
		// (the lists back to their first size: a level's high-water mark isn't kept for the next; they grow again as needed)
		if (this.listCap > this.firstLists) this.growLists(this.firstLists);
		this.runDeferredNow();
		boolean renewed = this.renewArena();
		long used, cap, recUsed, recCap;
		synchronized (this.quadAlloc) {
			used = this.quadAlloc.used();
			cap = this.quadAlloc.capacity();
		}
		recUsed = this.recAlloc.used();
		recCap = this.recAlloc.capacity();
		if (mcopt.metal.Log.ON) System.out.printf("mcopt-own reset: %d meshes released; arena %.1f -> %.1f of %.0f MB used (was %.0f)" + (renewed ? ", pages renewed" : ", kept") + ", records %d of %d, lists %d, orphans swept so far %d; own Metal buffers %d, %.1f MB%n",
			meshesBefore, usedBefore * (double) ARENA_QUAD / 1048576, used * (double) ARENA_QUAD / 1048576, cap * (double) ARENA_QUAD / 1048576,
			capBefore * (double) ARENA_QUAD / 1048576, recUsed, recCap, this.listCap, this.orphansSwept,
			OwnNative.liveBuffers(), OwnNative.liveBufferBytes() / 1048576.0);
	}

	/**
	 * disposeAll, once every unit is free (GPU idle): the arena as a fresh buffer of the same size. Freed units keep their pages
	 * resident (the allocator reuses offsets, the system never gets them back), so a level's high-water mark of touched arena pages
	 * stayed in the process across every later world: tsorted's sorted copies (and orders) spread a level over ~30-50 MB more of it.
	 * A new shared buffer's pages are only made resident as the next level's sections are written. False (kept) if any unit is live.
	 */
	private boolean renewArena() {
		synchronized (this.growLock) {  // (a growth copies from the old buffer without arenaLock)
			return this.renewArenaLocked();
		}
	}

	private boolean renewArenaLocked() {
		this.arenaLock.writeLock().lock();
		try {
			synchronized (this.quadAlloc) {
				if (this.quadAlloc.used() > (OwnPosTable.ON ? OwnPosTable.UNITS : 0)) return false;
			}
			long buffer = OwnNative.buffer(this.ctx, (long) this.arenaPhysicalUnits * ARENA_QUAD, true);
			long old = this.arenaBuffer;
			this.arenaAddress = OwnNative.contents(buffer);  // (a new address: exactPos's table is written again, posTableArena)
			this.arenaBuffer = buffer;
			OwnNative.release(old);
			return true;
		} finally {
			this.arenaLock.writeLock().unlock();
		}
	}

	/** The queued events (publish, clear, release, resort), in order. Render thread. */
	private void processEvents() {
		for (Object e; (e = this.events.poll()) != null; ) {
			switch (e) {
				case Publish p -> {
					this.publish(p);
				}
				case Clear c -> {
					this.setSlot(c.slot, null, 0, 0, 0, 0);
				}
				case Release r -> {
					this.release(r.mesh);
				}
				case Resort r -> {
					this.resort(r);
				}
				default -> throw new IllegalStateException();
			}
		}
	}

	/** Every deferred action (and native buffer release) now: only when the GPU is idle (disposeAll). */
	private void runDeferredNow() {
		for (Long b; (b = this.releaseQueue.poll()) != null; ) OwnNative.release(b);
		while (!this.deferred.isEmpty()) ((Runnable) this.deferred.pollFirst()[1]).run();
	}

	private long orphansSwept, orphanSweepAt;

	/**
	 * Meshes stored but never published within 10 s (compile results of a dispatcher that is gone, or superseded before vanilla set
	 * them): vanilla never releases them, so they'd hold their arena units forever. Every 5 s, render thread.
	 */
	private void sweepOrphans() {
		long now = System.nanoTime();
		if (now < this.orphanSweepAt) return;
		this.orphanSweepAt = now + 5_000_000_000L;
		for (java.util.Map.Entry<Object, OwnMesh> e : this.meshes.entrySet()) {
			OwnMesh m = e.getValue();
			if (!m.published && m.slot < 0 && now - m.storedNs > 10_000_000_000L) {
				this.release(e.getKey());
				this.orphansSwept++;
			}
		}
	}

	// ---- render thread: the frame ----

	private void beginFrame() {
		this.beginFrame0();
	}

	private void beginFrame0() {
		this.frame++;
		for (Long b; (b = this.releaseQueue.poll()) != null; ) {
			long handle = b;
			this.later(() -> ARENA_GROWER.execute(() -> OwnNative.release(handle)));  // (unmapping hundreds of MB takes its time)
		}
		while (!this.deferred.isEmpty() && (long) this.deferred.peekFirst()[0] <= this.frame - FRAMES) ((Runnable) this.deferred.pollFirst()[1]).run();
		int k = (int) (this.frame % FRAMES);
		this.dirtyCount[k] = 0;
		this.processEvents();
		this.sweepOrphans();
		if (OwnPosTable.ON) {
			// exactPos: table entries the published quads use, into the arena (after the events: each was queued after its entries)
			this.arenaLock.readLock().lock();
			try {
				if (this.posTableArena != this.arenaAddress) this.posTableSynced = 0;
				this.posTableSynced = OwnPosTable.sync(this.arenaAddress, this.posTableSynced);
				this.posTableArena = this.arenaAddress;
			} finally {
				this.arenaLock.readLock().unlock();
			}
		}
		// bring this frame's copy of the section table up to date: the slots changed in the frames since it was last used
		long table = this.tableAddresses[k];
		for (int f = 0; f < FRAMES; f++) {
			int[] d = this.dirty[f];
			for (int i = 0, n = this.dirtyCount[f]; i < n; i++) {
				int slot = d[i];
				MemoryUtil.memCopy(this.master + (long) slot * SECTION_BYTES, table + (long) slot * SECTION_BYTES, SECTION_BYTES);
			}
		}
		int live = (int) this.recAlloc.used();
		if (live > this.listCap) this.growLists(Integer.highestOneBit(live) * 2);
		this.growAhead(live);
		this.pickRing();
	}



	void later(Runnable r) {
		this.deferred.addLast(new Object[] {this.frame, r});
	}

	private void publish(Publish p) {
		OwnMesh m = this.meshes.get(p.mesh);
		if (m != null) m.published = true;
		if (m != null && m.recStart < 0) this.buildRecords(m, p.slot);
		if (OwnTieGroups.ON && m != null && !m.grpDone) this.publishGroups(m);
		if (QUAD_OWNERS && m != null) {
			for (int li = 0; li < 2; li++) {
				Layer l = m.layers[li];
				if (l == null) continue;
				this.ensureQuadOwner(l.quadStart + l.quadCount);
				for (int q = 0; q < l.quadCount; q++) RawMem.putInt(this.quadOwnerAddress + (long) (l.quadStart + q) * 4, p.slot);
				if (QUADS_BOX) for (int q = 0; q < l.quadCount; q++) this.putBox(l.quadStart + q);
			}
		}
		this.setSlot(p.slot, m, p.x, p.y, p.z, (int) (p.uploadedMs - this.baseMs));
	}

	private void buildRecords(OwnMesh m, int slot) {
		int n = 0;
		for (int li = 0; li < 2; li++) if (m.layers[li] != null) n += m.layers[li].runs.length / RUN_INTS;
		Layer t = m.layers[2];
		m.tRecCount = t == null ? 0 : (t.quadCount + RUN - 1) / RUN;
		m.tRecStart = n;
		n += m.tRecCount;
		boolean sorted = TS_BUILD && m.tRecCount > 0 && m.sortStart >= 0;
		if (sorted) n += m.tRecCount;
		m.recCount = n;
		if (n == 0) {
			m.recStart = 0;
			return;
		}
		int start = this.recAlloc.alloc(n);
		if (start < 0) {
			this.growRecs(Math.max(this.recAlloc.capacity() * 2, this.recAlloc.capacity() + n * 2));
			start = this.recAlloc.alloc(n);
		}
		m.recStart = start;
		long a = this.recAddress + (long) start * REC_BYTES;
		for (int li = 0; li < 2; li++) {
			Layer l = m.layers[li];
			if (l == null) continue;
			int[] bucketMax = null;
			if (OwnQuads.BUCKET_CLASS) {
				// (mesher bucketClass: the largest unit of each facing bucket of this layer, for the cull's size class)
				bucketMax = new int[8];
				for (int r = 0; r < l.runs.length; r += RUN_INTS) bucketMax[l.runs[r + 2]] = Math.max(bucketMax[l.runs[r + 2]], l.runs[r + 1] - 1);
			}
			int[] hint = null;
			if (OwnQuads.BUCKET_SUFFIX) {
				// (bucketClass=suffix: per unit, the largest count - 1 of it and the later units of its bucket)
				hint = new int[l.runs.length / RUN_INTS];
				int[] run = new int[8];
				for (int r = l.runs.length - RUN_INTS; r >= 0; r -= RUN_INTS) {
					int b = l.runs[r + 2];
					run[b] = Math.max(run[b], l.runs[r + 1] - 1);
					hint[r / RUN_INTS] = run[b];
				}
			}
			for (int r = 0; r < l.runs.length; r += RUN_INTS, a += REC_BYTES) {
				RawMem.putInt(a, l.quadStart + l.runs[r]);
				RawMem.putInt(a + 4, slot);
				RawMem.putInt(a + 8, (l.runs[r + 1] - 1) | l.runs[r + 2] << 6 | li << 9 | (hint != null ? hint[r / RUN_INTS] << 11 : bucketMax == null ? 0 : bucketMax[l.runs[r + 2]] << 11)
					| (l.qrecUnit >= 0 ? OwnQrec.META : 0));
				RawMem.putInt(a + 12, l.runs[r + 3]);
				// -Dmcopt.own.mesh.subbox: sub-box nibbles in lo / hi bits 24-31 and +28 (zero without: the union box only)
				int s0 = l.subs == null ? 0 : l.subs[2 * (r / RUN_INTS)], s1 = l.subs == null ? 0 : l.subs[2 * (r / RUN_INTS) + 1];
				RawMem.putInt(a + 16, l.runs[r + 4] | (s0 & 255) << 24);
				RawMem.putInt(a + 20, l.runs[r + 5] | (s0 >>> 8 & 255) << 24);
				RawMem.putInt(a + 28, s1);
				RawMem.putInt(a + 24, -1);
			}
		}
		m.tRecStart += start;
		for (int i = 0; i < m.tRecCount; i++, a += REC_BYTES) {
			int c = Math.min(RUN, t.quadCount - i * RUN);
			RawMem.putInt(a, m.permStart * (ARENA_QUAD / 4) + i * RUN);
			RawMem.putInt(a + 4, slot);
			RawMem.putInt(a + 8, (c - 1) | 6 << 6 | 2 << 9);
			RawMem.putInt(a + 12, t.quadStart);
			RawMem.putInt(a + 16, 0);
			RawMem.putInt(a + 20, 255 | 255 << 8 | 255 << 16);
			RawMem.putInt(a + 24, -1);
			RawMem.putInt(a + 28, 0);  // (no sub-boxes; a reused slot may hold an opaque unit's)
		}
		if (sorted) {
			m.sRecStart = m.tRecStart + m.tRecCount;
			writeSortedRecs(a, m.tRecCount, t.quadCount, m.sortStart, slot);
		}
	}

	/** TS_BUILD: units records of a sorted translucent copy at quad index first (64-byte quads), n quads, meta bit 18. */
	private static void writeSortedRecs(long a, int units, int n, int first, int slot) {
		for (int i = 0; i < units; i++, a += REC_BYTES) {
			int c = Math.min(RUN, n - i * RUN);
			RawMem.putInt(a, first + i * RUN);
			RawMem.putInt(a + 4, slot);
			RawMem.putInt(a + 8, (c - 1) | 6 << 6 | 2 << 9 | 1 << 18);
			RawMem.putInt(a + 12, 0);
			RawMem.putInt(a + 16, 0);
			RawMem.putInt(a + 20, 255 | 255 << 8 | 255 << 16);
			RawMem.putInt(a + 24, -1);
			RawMem.putInt(a + 28, 0);
		}
	}

	/**
	 * TS_BUILD: the n quads of the layer at quad index quadStart copied in the order at arena units perm (u32 entries) into new arena
	 * units; returns the first (also the copy's first quad index: 64-byte units).
	 */
	private int sortedCopy(int quadStart, int perm, int n) {
		return this.sortedCopy(quadStart, perm, n, n);
	}

	/** count entries of the order at perm, quad indices below layerQuads. */
	private int sortedCopy(int quadStart, int perm, int count, int layerQuads) {
		int n = count;
		int start = this.allocLocked(Math.max(1, n));
		try {
			long src = this.arenaAddress + (long) quadStart * ARENA_QUAD, ord = this.arenaAddress + (long) perm * ARENA_QUAD,
				dst = this.arenaAddress + (long) start * ARENA_QUAD;
			for (int i = 0; i < n; i++) {
				int q = RawMem.getInt(ord + 4L * i);
				if (q >= 0 && q < layerQuads) MemoryUtil.memCopy(src + (long) q * ARENA_QUAD, dst + (long) i * ARENA_QUAD, ARENA_QUAD);
			}
		} finally {
			this.arenaLock.readLock().unlock();
		}
		return start;
	}

	private void setSlot(int slot, @Nullable OwnMesh m, int x, int y, int z, int uploadMs) {
		if (slot >= this.slotCap) this.growSlots(Integer.highestOneBit(slot) * 2);
		OwnMesh old = this.slotMesh[slot];
		boolean tieChange = OwnTieGroups.ON && old != m;
		if (tieChange) {
			// the cross-section directory and the UNKNOWN count follow what each slot holds: the old mesh leaves while it is still the
			// slot's (others' overhangs into it uncounted against its quads, then its own records), the new one joins below
			if (old != null) {
				long a = this.master + (long) slot * SECTION_BYTES;
				int px = RawMem.getInt(a), py = RawMem.getInt(a + 4), pz = RawMem.getInt(a + 8);
				if (old.dirSlot == slot) {
					this.tieDir.uninstalling(slot, px, py, pz);
					if (old.dirIds != null) this.tieDir.remove(old.dirIds);
					old.dirIds = null;
					old.dirSlot = -1;
				}
				if (this.tieSlots.remove(OwnTieGroups.Dir.pack(px, py, pz), slot)) this.tieOrigin(px, py, pz, -1);
				if (old.grpStart == OwnTieGroups.UNKNOWN) this.tieUnknown--;
			}
			if (m != null && m.dirSlot >= 0 && m.dirSlot != slot) {
				// (moved from another slot: it leaves that one first)
				long a = this.master + (long) m.dirSlot * SECTION_BYTES;
				this.tieDir.uninstalling(m.dirSlot, RawMem.getInt(a), RawMem.getInt(a + 4), RawMem.getInt(a + 8));
				if (m.dirIds != null) this.tieDir.remove(m.dirIds);
				m.dirIds = null;
				m.dirSlot = -1;
			}
		}
		if (old != null && old != m) old.slot = -1;
		this.slotMesh[slot] = m;
		if (m != null) m.slot = slot;
		if (tieChange && m != null) {
			Integer prev = this.tieSlots.put(OwnTieGroups.Dir.pack(x, y, z), slot);
			if (prev == null) this.tieOrigin(x, y, z, 1);
			m.dirIds = m.edges == null ? null : this.tieDir.add(slot, m.edges, x, y, z);
			m.dirSlot = slot;
			this.tieDir.installed(slot, x, y, z);
			if (m.grpStart == OwnTieGroups.UNKNOWN) this.tieUnknown++;
		}
		boolean hasT = m != null && m.tRecCount > 0;
		if (this.tSlots.get(slot) != hasT) {
			this.tSlots.set(slot, hasT);
			this.tSlotsVersion++;
		}
		this.maxSlot = Math.max(this.maxSlot, slot);
		if (CULL_LIST) this.filled.set(slot, m != null && m.recCount > 0);
		long a = this.master + (long) slot * SECTION_BYTES;
		this.cullKeep.version++;
		if (m != null) this.cullKeep.lastUpload = Math.max(this.cullKeep.lastUpload, uploadMs);
		RawMem.putInt(a, x);
		RawMem.putInt(a + 4, y);
		RawMem.putInt(a + 8, z);
		RawMem.putInt(a + 12, uploadMs);
		RawMem.putInt(a + 16, m == null ? 0 : m.recStart);
		RawMem.putInt(a + 20, m == null ? 0 : m.recCount);
		// pad0: where the section's cutout records are (buildRecords lays out solid runs, then cutout runs, then translucent): bit 31 set,
		// bits 16-30 the cutout units, bits 0-15 the solid units before them (terrain.metal fragRedraw walks just that run)
		int solidUnits = m == null || m.layers[0] == null ? 0 : m.layers[0].runs.length / RUN_INTS;
		int cutoutUnits = m == null || m.layers[1] == null ? 0 : m.layers[1].runs.length / RUN_INTS;
		RawMem.putInt(a + 24, solidUnits <= 0xFFFF && cutoutUnits <= 0x7FFF ? 1 << 31 | cutoutUnits << 16 | solidUnits : 0);
		if (OwnTieGroups.ON && OwnTieGroups.BLOCKS) RawMem.putInt(a + 28, m == null ? 0 : m.grpStart);  // (Section.pad1: the tie-group block, 0 = none)
		int k = (int) (this.frame % FRAMES);
		if (this.dirtyCount[k] == this.dirty[k].length) this.dirty[k] = Arrays.copyOf(this.dirty[k], this.dirty[k].length * 2);
		this.dirty[k][this.dirtyCount[k]++] = slot;
	}

	private void release(Object mesh) {
		OwnMesh m = this.meshes.remove(mesh);
		if (m == null) return;
		if (m.slot >= 0 && this.slotMesh[m.slot] == m) this.setSlot(m.slot, null, 0, 0, 0, 0);
		this.later(() -> {
			synchronized (this.quadAlloc) {
				for (Layer l : m.layers) {
					if (l == null) continue;
					if (l.qrecUnit >= 0) this.quadAlloc.free(l.qrecUnit, l.qrecUnits);
					else this.quadAlloc.free(l.quadStart, l.quadCount);
					if (l.rawUnits > 0) this.quadAlloc.free(l.raw, l.rawUnits);
				}
				if (m.permStart >= 0) this.quadAlloc.free(m.permStart, m.permUnits);
				if (m.fPerm >= 0) this.quadAlloc.free(m.fPerm, m.fPermUnits);
				if (m.sortStart >= 0) this.quadAlloc.free(m.sortStart, Math.max(1, m.sortUnits));
				if (m.fSort >= 0) this.quadAlloc.free(m.fSort, Math.max(1, m.fSortUnits));
			}
			if (m.recStart >= 0 && m.recCount > 0) this.recAlloc.free(m.recStart, m.recCount);
			if (m.grpWords > 0 && m.grpStart != OwnTieGroups.UNKNOWN && this.grpAlloc != null) {
				this.grpAlloc.free(m.grpStart, m.grpWords);
			}
			if (m.fRec >= 0) this.recAlloc.free(m.fRec, m.fRecCount);
			if (m.fsRec >= 0) this.recAlloc.free(m.fsRec, m.fRecCount);
			if (m.eFull != 0) MemoryUtil.nmemFree(m.eFull);
			if (m.eFilt != 0) MemoryUtil.nmemFree(m.eFilt);
		});
	}

	/** cullList: the slots to visit, ascending, into `out`; f is the frame's CullFrame. */
	private int listSections(long f, long out, int distance) {
		float[] p = new float[16];
		for (int i = 0; i < 16; i++) p[i] = RawMem.getFloat(f + i * 4L);
		for (int i = 0; i < 16; i += 4) p[i + 3] += 16 * (Math.max(p[i], 0) + Math.max(p[i + 1], 0) + Math.max(p[i + 2], 0)) + 1;  // (the box's far corner)
		int bx = RawMem.getInt(f + 64), by = RawMem.getInt(f + 68), bz = RawMem.getInt(f + 72);
		float ox = RawMem.getFloat(f + 80), oy = RawMem.getFloat(f + 84), oz = RawMem.getFloat(f + 88);
		int cx = bx >> 4, cy = by >> 4, cz = bz >> 4, n = 0;
		for (int slot = this.filled.nextSetBit(0); slot >= 0; slot = this.filled.nextSetBit(slot + 1)) {
			long a = this.master + (long) slot * SECTION_BYTES;
			int x = RawMem.getInt(a), y = RawMem.getInt(a + 4), z = RawMem.getInt(a + 8);
			int dx = Math.max(0, Math.abs((x >> 4) - cx) - 1), dz = Math.max(0, Math.abs((z >> 4) - cz) - 1);
			if (dx * dx + dz * dz >= distance * distance || Math.abs((y >> 4) - cy) > distance) continue;
			float rx = x - bx + ox, ry = y - by + oy, rz = z - bz + oz;
			if (p[0] * rx + p[1] * ry + p[2] * rz + p[3] < 0 || p[4] * rx + p[5] * ry + p[6] * rz + p[7] < 0
				|| p[8] * rx + p[9] * ry + p[10] * rz + p[11] < 0 || p[12] * rx + p[13] * ry + p[14] * rz + p[15] < 0) continue;
			RawMem.putInt(out + 4L * n++, slot);
		}
		return n;
	}

	/** -Dmcopt.own.frag.cullKeep. */
	private final OwnCullKeep cullKeep = new OwnCullKeep();

	private void growSlots(int cap) {
		int oldCap = this.slotCap;
		long master = MemoryUtil.nmemCalloc(cap, SECTION_BYTES);
		if (this.master != 0) {
			MemoryUtil.memCopy(this.master, master, (long) this.slotCap * SECTION_BYTES);
			MemoryUtil.nmemFree(this.master);
		}
		this.master = master;
		for (int i = 0; i < FRAMES; i++) {
			long old = this.tables[i];
			if (old != 0) this.later(() -> OwnNative.release(old));
			this.tables[i] = OwnNative.buffer(this.ctx, (long) cap * SECTION_BYTES, true);
			this.tableAddresses[i] = OwnNative.contents(this.tables[i]);
			MemoryUtil.memCopy(master, this.tableAddresses[i], (long) cap * SECTION_BYTES);
			long oldMask = this.masks[i];
			if (oldMask != 0) this.later(() -> OwnNative.release(oldMask));
			this.masks[i] = OwnNative.buffer(this.ctx, CULL_LIST ? cap * 4L : cap / 8L, true);
			this.maskAddresses[i] = OwnNative.contents(this.masks[i]);
		}
		this.slotMesh = Arrays.copyOf(this.slotMesh, cap);
		this.slotCap = cap;
	}

	/**
	 * Quad's bounds from its four compact vertices: section-relative, in quarter blocks from -8 (a compact coordinate c is
	 * c / 2048 - 8 blocks, so c >> 9 quarters), min rounded down and max up (never smaller than the quad); lo x, y, z then hi
	 * x, y, z as bytes.
	 */
	private static int gridOf(float p) {
		return Math.max(0, Math.min(65535, Math.round((p + 8f) * 2048f)));
	}

	private void putBox(int quad) {
		long v = this.arenaAddress + (long) quad * ARENA_QUAD;
		long tmp = 0;
		if (OwnQrec.ON) {
			// (quad is a record id: its corners decoded into 64 bytes first)
			tmp = MemoryUtil.nmemAlloc(64);
			for (int c = 0; c < 4; c++) OwnQrec.decode(this.arenaAddress + (long) quad * OwnQrec.BYTES, c, tmp + 16L * c, this.arenaAddress);
			v = tmp;
		}
		int lx = 255, ly = 255, lz = 255, hx = 0, hy = 0, hz = 0;
		for (int c = 0; c < 4; c++, v += 16) {
			int x = RawMem.getShort(v) & 0xFFFF, y = RawMem.getShort(v + 2) & 0xFFFF, z = RawMem.getShort(v + 4) & 0xFFFF;
			if (OwnPosTable.ON) {
				// (table codes: the exact coordinate, as a grid code rounded outwards per side below; conservative)
				if (x >= OwnPosTable.BASE) x = gridOf(OwnPosTable.decode(x));
				if (y >= OwnPosTable.BASE) y = gridOf(OwnPosTable.decode(y));
				if (z >= OwnPosTable.BASE) z = gridOf(OwnPosTable.decode(z));
			}
			lx = Math.min(lx, x >> 9);
			ly = Math.min(ly, y >> 9);
			lz = Math.min(lz, z >> 9);
			hx = Math.max(hx, Math.min(255, (x + 511) >> 9));
			hy = Math.max(hy, Math.min(255, (y + 511) >> 9));
			hz = Math.max(hz, Math.min(255, (z + 511) >> 9));
		}
		if (tmp != 0) MemoryUtil.nmemFree(tmp);
		long b = this.quadBoxAddress + (long) quad * 8;
		RawMem.putInt(b, lx | ly << 8 | lz << 16);
		RawMem.putInt(b + 4, hx | hy << 8 | hz << 16);
	}




	/**
	 * -Dmcopt.own.mesh.tieGroups: m's groups with absolute records into the tie-group buffer (Section.pad1 = the block), and the per-ID
	 * S bits of its quads (its id ranges cleared first: they may have held a released mesh's bits). A mismatch between the worker's
	 * unit counts and the stored layers drops the mesh's groups (counted).
	 */
	private void publishGroups(OwnMesh m) {
		m.grpDone = true;
		int[] g = m.groups;
		int[] su = new int[2];
		for (int li = 0; li < 2; li++) su[li] = m.layers[li] == null ? 0 : m.layers[li].runs.length / RUN_INTS;
		if (su[0] + su[1] == 0) return;  // (no opaque units: nothing to group, 0)
		boolean known = g != null && g[0] == su[0] && g[1] == su[1];
		// tieClose: the mesh's opaque records get their rings (all TIE_NONE when unknown: the frame falls back while it is installed)
		if (OwnTieGroups.CLOSE) this.writeRing(m, su[0] + su[1], known ? g : null);
		if (OwnTieGroups.BLOCKS) {
			// the mesh's quad ids lose any S bits a released mesh left on them FIRST, whatever follows (no groups, unknown): a stale S
			// bit takes a quad out of phase B's main entries, and with no group in its section the closure never draws it (missing geometry)
			this.ensureSBits(quadIdCapacity());
			for (int li = 0; li < 2; li++) {
				Layer l = m.layers[li];
				if (l != null) for (int q = 0; q < l.quadCount; q++) this.sBit(l.quadStart + q, false);
			}
		}
		if (!known) {
			// fail-closed: not grouped (vanilla's store path), too large, or the worker's units don't match the stored layers
			m.grpStart = OwnTieGroups.UNKNOWN;
			return;
		}
		if (g[2] == 0 || !OwnTieGroups.BLOCKS) return;  // (grouped, no groups: 0; or tieClose alone: no blocks)
		int groups = g[2], words = 2 + g.length - 3;
		if (this.grpAlloc == null) {
			int cap = 1 << 16;
			this.grpBuffer = OwnNative.buffer(this.ctx, cap * 4L, true);
			this.grpAddress = OwnNative.contents(this.grpBuffer);
			MemoryUtil.memSet(this.grpAddress, 0, cap * 4L);
			this.grpAlloc = new OwnAlloc(cap);
			this.grpAlloc.alloc(1);  // (word 0: a Section's 0 means no groups)
		}
		int start = this.grpAlloc.alloc(words);
		if (start < 0) {
			int cap = this.grpAlloc.capacity(), newCap = Math.max(cap * 2, cap + words * 2);
			long buffer = OwnNative.buffer(this.ctx, newCap * 4L, true), address = OwnNative.contents(buffer);
			MemoryUtil.memSet(address, 0, newCap * 4L);
			MemoryUtil.memCopy(this.grpAddress, address, cap * 4L);
			long old = this.grpBuffer;
			this.later(() -> OwnNative.release(old));
			this.grpBuffer = buffer;
			this.grpAddress = address;
			this.grpAlloc.grow(newCap);
			start = this.grpAlloc.alloc(words);
		}
		long a = this.grpAddress + start * 4L;
		RawMem.putInt(a, words - 2);
		RawMem.putInt(a + 4, groups);
		a += 8;
		for (int i = 3; i < g.length; ) {
			int h = g[i], n = h & 0xFFFF;
			RawMem.putInt(a, h);
			a += 4;
			int[] nl = new int[2];
			for (int j = 0; j < n; j++) nl[g[i + 1 + j] >>> 6 < su[0] ? 0 : 1]++;
			for (int j = 0; j < n; j++) {
				int e = g[i + 1 + j], u = e >>> 6, lq = e & 63, li = u < su[0] ? 0 : 1;
				int r = m.recStart + u;
				if (r >= 1 << 26) throw new IllegalStateException("tieGroups: record " + r + " >= 2^26");
				RawMem.putInt(a, r << 6 | lq);
				a += 4;
				Layer l = m.layers[li];
				int id = l.quadStart + l.runs[(u - (li == 0 ? 0 : su[0])) * RUN_INTS] + lq;
				if (nl[li] >= 2) this.sBit(id, true);
			}
			i += 1 + n;
		}
		m.grpStart = start;
		m.grpWords = words;
	}

	/** tieClose: m's opaque records' rings (OwnTieGroups.rings) from its groups (g null: none known). */
	private void writeRing(OwnMesh m, int units, int @Nullable [] g) {
		int need = m.recStart + units;
		if (need > this.tieRingCap) {
			int cap = Math.max(need, Math.max(this.recAlloc.capacity(), this.tieRingCap * 2));
			long buffer = OwnNative.buffer(this.ctx, 4L * cap, true), address = OwnNative.contents(buffer);
			MemoryUtil.memSet(address, 0xFF, 4L * cap);
			if (this.tieRing != 0) {
				MemoryUtil.memCopy(this.tieRingAddress, address, 4L * this.tieRingCap);
				long old = this.tieRing;
				this.later(() -> OwnNative.release(old));
			}
			this.tieRing = buffer;
			this.tieRingAddress = address;
			this.tieRingCap = cap;
		}
		long base = this.tieRingAddress + 4L * m.recStart;
		int[] ring = OwnTieGroups.rings(g, units, m.recStart);
		for (int u = 0; u < units; u++) RawMem.putInt(base + 4L * u, ring[u]);
	}

	/** tieClose: the rings (0 until a mesh is published with tieClose). */
	long tieRing() {
		return this.tieRing;
	}

	/**
	 * tieClose: why this frame must draw without uocc (0 = it need not), checked before the cull is encoded: 2 a cross-section tie
	 * candidate installed, 3 a section whose components aren't known, 4 the installed sections' coordinates can reach TOL's float32
	 * scope from this camera (OwnTieGroups.inScope); 1 and 5 only forced (tieCloseForce). With -Dmcopt.metal.inFlight > 2 tieClose is
	 * off (OwnFrag.tieCloseOn), not a fallback. Capacity, by construction: a list (A, T or B) holds each record of this frame's cull
	 * at most once, and promotion only moves a record from T / B into A, so listCap >= the records in use suffices; if it is short
	 * here (beginFrame grows it every frame) the lists grow now,
	 * before encoding.
	 */
	int tieCloseFallback() {
		if (TIE_FORCE > 0) return TIE_FORCE;
		long used = this.recAlloc.used();
		if (this.listCap < used) this.growLists(Integer.highestOneBit((int) used) * 2);
		if (!OwnTieGroups.ON) return 0;  // (tieClose off: OwnFrag.tieCloseOn)
		if (this.tieDir.pairs > 0) return 2;
		if (this.tieUnknown > 0) return 3;
		if (!this.tieInScope()) return 4;
		return 0;
	}


	/** The installed sections can't reach TOL's scope from the main pass's camera (none recorded yet: not in scope). */
	private boolean tieInScope() {
		if (this.tieCam == null) return false;
		if (this.tieOrigins[0].isEmpty()) return true;
		int[] lo = new int[3], hi = new int[3];
		for (int k = 0; k < 3; k++) {
			lo[k] = this.tieOrigins[k].firstKey();
			hi[k] = this.tieOrigins[k].lastKey();
		}
		return OwnTieGroups.inScope(lo, hi, OwnTieGroups.local(), this.tieCam, this.tieCamOff);
	}

	/** The installed sections' block origins per axis (counts), for the scope check. */
	@SuppressWarnings("unchecked")
	private final java.util.TreeMap<Integer, Integer>[] tieOrigins = new java.util.TreeMap[] {new java.util.TreeMap<>(), new java.util.TreeMap<>(), new java.util.TreeMap<>()};
	/** The main pass's camera block and CameraOffset this frame (null before the first frame). */
	private int @Nullable [] tieCam;
	private final float[] tieCamOff = new float[3];

	private void tieOrigin(int x, int y, int z, int d) {
		int[] o = {x, y, z};
		for (int k = 0; k < 3; k++) this.tieOrigins[k].merge(o[k], d, (a, b) -> a + b == 0 ? null : a + b);
	}

	private int quadIdCapacity() {
		synchronized (this.quadAlloc) {
			return quadIds(this.quadAlloc.capacity());
		}
	}

	/** The S bitset covers quad ids [0, ids) (grown by copy; the old one released later). */
	private void ensureSBits(int ids) {
		int words = (ids + 31) / 32;
		if (words <= this.sBitsWords) return;
		words = Math.max(words, this.sBitsWords * 2);
		long buffer = OwnNative.buffer(this.ctx, words * 4L, true), address = OwnNative.contents(buffer);
		MemoryUtil.memSet(address, 0, words * 4L);
		if (this.sBits != 0) {
			MemoryUtil.memCopy(this.sBitsAddress, address, this.sBitsWords * 4L);
			long old = this.sBits;
			this.later(() -> OwnNative.release(old));
		}
		this.sBits = buffer;
		this.sBitsAddress = address;
		this.sBitsWords = words;
	}

	private void sBit(int id, boolean on) {
		long w = this.sBitsAddress + (id >>> 5) * 4L;
		int v = RawMem.getInt(w), b = 1 << (id & 31);
		RawMem.putInt(w, on ? v | b : v & ~b);  // (one aligned word store: a GPU read sees the old or the new word)
	}

	/**
	 * -Dmcopt.own.mesh.tieGroups: this frame must not rely on the tie groups (a consumer uses its ordered fallback): a cross-section
	 * tie candidate is installed, or a section whose groups aren't known.
	 */
	boolean tieFallback() {
		return OwnTieGroups.fallback(OwnTieGroups.ON, this.tieDir.pairs, this.tieUnknown, this.tieInScope());
	}

	/** The tie-group buffer and the S bitset (0 until the first published group), for the per-quad path. */
	long tieGroupBuffer() {
		return this.grpBuffer;
	}

	long tieSBits() {
		return this.sBits;
	}

	/** The quad ids an arena of units can hold: units (64 bytes a quad), or with qrec its 40-byte record ids. */
	private static int quadIds(int units) {
		return OwnQrec.ON ? (int) Math.min(Integer.MAX_VALUE, (long) units * 8 / 5 + 8) : units;
	}

	/** The per-quad path's per-quad buffers cover units [0, units). */
	private void ensureQuadOwner(int units) {
		if (units <= this.quadOwnerCap) return;
		int cap;
		synchronized (this.quadAlloc) {
			cap = Math.max(units, quadIds(this.quadAlloc.capacity()));
		}
		long owner = OwnNative.buffer(this.ctx, (long) cap * 4, true), address = OwnNative.contents(owner);
		if (this.quadOwner != 0) {
			MemoryUtil.memCopy(this.quadOwnerAddress, address, (long) this.quadOwnerCap * 4);
			long old = this.quadOwner, a = this.qPrev, b = this.qCur;
			long[] vis = this.rVis.clone();
			this.later(() -> {
				OwnNative.release(old);
				if (RING) {
					for (long v : vis) OwnNative.release(v);
				} else {
					OwnNative.release(a);
					OwnNative.release(b);
				}
			});
		}
		if (QUADS_BOX) {
			long box = OwnNative.buffer(this.ctx, (long) cap * 8, true), boxAddress = OwnNative.contents(box);
			if (this.quadBox != 0) {
				MemoryUtil.memCopy(this.quadBoxAddress, boxAddress, (long) this.quadOwnerCap * 8);
				long old = this.quadBox;
				this.later(() -> OwnNative.release(old));
			}
			this.quadBox = box;
			this.quadBoxAddress = boxAddress;
		}
		this.quadOwner = owner;
		this.quadOwnerAddress = address;
		this.quadOwnerCap = cap;
		this.qWords = (cap + 31) / 32;
		if (RING) {
			// (fresh copies are zero: phase A draws nothing from them, phase B tests every quad)
			for (int i = 0; i < 4; i++) this.rVis[i] = OwnNative.buffer(this.ctx, this.qWords * 4L, false);
			this.pickRing();
		} else {
			this.qPrev = OwnNative.buffer(this.ctx, this.qWords * 4L, false);
			this.qCur = OwnNative.buffer(this.ctx, this.qWords * 4L, false);
		}
	}

	/** The index regions hold every live quad once per phase (6 indices each). */
	private void ensureQuadIndices() {
		long used;
		synchronized (this.quadAlloc) {
			used = this.quadAlloc.used();
		}
		long need = 6 * Math.max(1L << 16, used);
		if (need <= this.qcap) return;
		int cap = (int) Math.min(Integer.MAX_VALUE / 8, Long.highestOneBit(need) * 2);
		for (int i = 0; i < RING_N; i++) {
			long old = this.rQIdx[i];
			if (old != 0) this.later(() -> OwnNative.release(old));
			this.rQIdx[i] = OwnNative.buffer(this.ctx, 2L * cap * 4, false);
			if (this.rQArgs[i] == 0) {
				this.rQArgs[i] = OwnNative.buffer(this.ctx, 256, 2);  // (bytes 128-175: the lists' mesh dispatches, OwnFrag.QMESH)
				this.rQArgsAddress[i] = OwnNative.contents(this.rQArgs[i]);
			}
		}
		this.qcap = cap / 6 * 6;  // (regions a whole number of quads: the quad-list draws read entry = vertex / 6)
		this.pickRing();
	}

	/** Unit records the record buffer holds (its index range; OwnFrag's occlusion masks follow it). */
	int recCapacity() {
		return this.recAlloc.capacity();
	}

	/** the visibility oracle (OwnFrag, -Dmcopt.own.oracle): the CPU-visible unit records (REC_BYTES each) and section table. */
	long recAddress() {
		return this.recAddress;
	}

	long masterAddress() {
		return this.master;
	}

	int slotCapacity() {
		return this.slotCap;
	}

	/** The arena buffer of this frame (OwnFrag's facing tally reads quads from it). */
	long arenaBuffer() {
		return this.arenaBuffer;
	}

	private void growRecs(int newCap) {
		long buffer = OwnNative.buffer(this.ctx, (long) newCap * REC_BYTES, true), address = OwnNative.contents(buffer);
		MemoryUtil.memCopy(this.recAddress, address, (long) this.recAlloc.capacity() * REC_BYTES);
		long old = this.recBuffer;
		this.later(() -> OwnNative.release(old));
		this.recBuffer = buffer;
		this.recAddress = address;
		this.recAlloc.grow(newCap);
		this.growVis(newCap);
	}

	/** growAhead's buffers being made, and the capacities they are for (0: not grown). Render thread. */
	private java.util.concurrent.@Nullable Future<?> ahead;
	private int aheadRecs, aheadLists;

	/**
	 * Under a sixteenth of the records or the lists free: the buffers of twice the size are made and wired in the background, and only then
	 * swapped in (made in the frame that needs them, they held it 15-37 ms). If they fill up before that, they grow at once as before.
	 */
	private void growAhead(int live) {
		if (this.ahead != null) {
			if (!this.ahead.isDone()) return;
			this.ahead = null;
			if (this.aheadRecs > this.recAlloc.capacity()) this.growRecs(this.aheadRecs);
			if (this.aheadLists > this.listCap) this.growLists(this.aheadLists);
			return;
		}
		int cap = this.recAlloc.capacity();
		this.aheadRecs = live > cap / 16 * 15 ? cap * 2 : 0;
		this.aheadLists = live > this.listCap / 16 * 15 ? this.listCap * 2 : 0;
		if (this.aheadRecs == 0 && this.aheadLists == 0) return;
		List<long[]> sizes = new java.util.ArrayList<>();
		if (this.aheadRecs > 0) sizes.add(new long[] {(long) this.aheadRecs * REC_BYTES, 1});
		if (this.aheadLists > 0) {
			for (int i = 0; i < RING_N; i++) {
				sizes.add(new long[] {4L * this.aheadLists * 4, 0});
				sizes.add(new long[] {(long) this.aheadLists * 4, 0});
			}
		}
		if (this.frag != null) this.frag.growSizes(this.aheadLists, this.aheadRecs, sizes);
		this.ahead = ARENA_GROWER.submit(() -> {
			for (long[] s : sizes) OwnNative.prepare(this.ctx, s[0], (int) s[1]);
		});
	}

	/** Before the level's buffers are reset: no growth ahead is left. */
	private void endAhead() {
		if (this.ahead != null) {
			try {
				this.ahead.get();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			} catch (java.util.concurrent.ExecutionException e) {
				System.out.println("mcopt-own: buffers ahead: " + e.getCause());
			}
			this.ahead = null;
		}
		OwnNative.dropPrepared();
	}

	private void growVis(int recCap) {
		long a = this.prevVis, b = this.curVis;
		if (a != 0) this.later(() -> {
			OwnNative.release(a);
			OwnNative.release(b);
		});
		this.visWords = (recCap + 31) / 32;
		this.prevVis = OwnNative.buffer(this.ctx, this.visWords * 4L, false);
		this.curVis = OwnNative.buffer(this.ctx, this.visWords * 4L, false);
	}

	/** The lists' size at a level's start: 32K, or what the last session needed (OwnArenaSizing.records). */
	private int firstLists = 1 << 15;

	private void growLists(int cap) {
		for (int i = 0; i < RING_N; i++) {
			long old = this.rLists[i], oldTested = this.rTested[i], oldFat = this.rFat[i];
			if (old != 0) this.later(() -> {
				OwnNative.release(old);
				OwnNative.release(oldTested);
				OwnNative.release(oldFat);
			});
			this.rLists[i] = OwnNative.buffer(this.ctx, 4L * cap * 4, false);
			this.rTested[i] = OwnNative.buffer(this.ctx, (long) cap * 4, false);
			this.rFat[i] = OwnNative.buffer(this.ctx, FAT ? 4L * cap * 32 : QUADS_FATT ? (long) cap * 32 : 16, false);
		}
		this.listCap = cap;
		this.pickRing();
	}

	/** This frame's copies (RING), or the only ones. */
	private void pickRing() {
		int i = RING ? (int) (this.frame % FRAMES) : 0;
		this.lists = this.rLists[i];
		this.tested = this.rTested[i];
		this.fat = this.rFat[i];
		if (this.rArgs[i] != 0) {
			this.args = this.rArgs[i];
			this.argsAddress = this.rArgsAddress[i];
		}
		if (this.rQIdx[i] != 0) {
			this.qIdx = this.rQIdx[i];
			this.qArgs = this.rQArgs[i];
			this.qArgsAddress = this.rQArgsAddress[i];
		}
		if (RING && this.rVis[0] != 0) {
			this.qPrev = this.rVis[(int) ((this.frame + 2) & 3)];  // frame - 2
			this.qCur = this.rVis[(int) (this.frame & 3)];
		}
	}

	/**
	 * Vanilla's opaque terrain group (solid, cutout) for this frame, into the level's open render pass. False when nothing
	 * could be drawn (no render encoder open): the caller then lets vanilla draw.
	 */
	public boolean drawOpaque(CameraRenderState camera, int renderDistance, long fadeMs, GpuSampler sampler, GpuTextureView atlas,
		List<SectionRenderDispatcher.RenderSection> visible) {
		if (!MetalBridge.inRenderPass(this.encoder)) return false;
		this.beginFrame();
		this.tFrNow = TFRUSTUM;
		boolean graph = GRAPH;
		boolean prefilter = PREFILTER;
		boolean quads = QUADS && !prefilter;
		boolean occ = OCC;
		int k = (int) (this.frame % FRAMES);
		GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer(), fog = RenderSystem.getShaderFog();
		GpuBuffer globals = RenderSystem.getGlobalSettingsUniform();
		if (projection == null || fog == null || globals == null) return false;
		Matrix4f proj = new Matrix4f();
		long pa = MetalBridge.bufferAddress(projection.buffer());
		if (pa != 0) proj.setFromAddress(pa + projection.offset());
		else proj.set(camera.projectionMatrix);
		Matrix4fc view = camera.viewRotationMatrix;
		Matrix4f clip = new Matrix4f(proj).mul(view);
		GpuBufferSlice terrain = RenderSystem.getDynamicUniforms().writeTerrainTransform(new Matrix4f(view), atlas.getWidth(0), atlas.getHeight(0));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long f = stack.ncalloc(16, 1, CULL_FRAME_BYTES);
			Vector4f pl = new Vector4f();
			int[] planes = {Matrix4fc.PLANE_NX, Matrix4fc.PLANE_PX, Matrix4fc.PLANE_NY, Matrix4fc.PLANE_PY};
			for (int i = 0; i < 4; i++) {
				clip.frustumPlane(planes[i], pl);
				RawMem.putFloat(f + i * 16L, pl.x);
				RawMem.putFloat(f + i * 16L + 4, pl.y);
				RawMem.putFloat(f + i * 16L + 8, pl.z);
				RawMem.putFloat(f + i * 16L + 12, pl.w);
			}
			int bx = camera.blockPos.getX(), by = camera.blockPos.getY(), bz = camera.blockPos.getZ();
			if (OwnTieGroups.ON) {
				// (tieCloseFallback's scope check: this pass's camera, as the CullFrame below gets it)
				this.tieCam = new int[] {bx, by, bz};
				this.tieCamOff[0] = (float) (bx - camera.pos.x);
				this.tieCamOff[1] = (float) (by - camera.pos.y);
				this.tieCamOff[2] = (float) (bz - camera.pos.z);
			}
			RawMem.putInt(f + 64, bx);
			RawMem.putInt(f + 68, by);
			RawMem.putInt(f + 72, bz);
			RawMem.putFloat(f + 80, (float) (bx - camera.pos.x));
			RawMem.putFloat(f + 84, (float) (by - camera.pos.y));
			RawMem.putFloat(f + 88, (float) (bz - camera.pos.z));
			RawMem.putInt(f + 96, bx >> 4);
			RawMem.putInt(f + 100, by >> 4);
			RawMem.putInt(f + 104, bz >> 4);
			RawMem.putInt(f + 112, renderDistance);
			RawMem.putInt(f + 116, this.maxSlot + 1);
			RawMem.putInt(f + 120, this.listCap);
			RawMem.putInt(f + 128, RUN);
			RawMem.putInt(f + 132, quads || prefilter ? 2 : occ ? 1 : 0);
			RawMem.putInt(f + 136, FAT ? 1 : 0);
			RawMem.putInt(f + 140, QUADS_FATT ? 1 : 0);  // (CullFrame.fatT: read only with occ 2)
			if (graph) {
				long m = this.maskAddresses[k];
				MemoryUtil.memSet(m, 0, this.slotCap / 8L);
				for (int i = 0, n = visible.size(); i < n; i++) {
					int slot = visible.get(i).index;
					if (slot < this.slotCap) {
						long w = m + (slot >>> 5) * 4L;
						RawMem.putInt(w, RawMem.getInt(w) | 1 << (slot & 31));
					}
				}
				RawMem.putInt(f + 124, 1);
			}
			int nowMs = (int) (Util.getMillis() - this.baseMs);
			// solid-section occlusion (OwnSolid): built before the cull, which tests units against it
			boolean solid = OwnSolid.ON;
			if (solid && this.solid == null) {
				this.solid = new OwnSolid(this.ctx);
			}
			if (this.solid != null) {
				this.solid.update();
				net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
				int fw = Minecraft.getInstance().gameRenderer.mainRenderTarget().width, fh = Minecraft.getInstance().gameRenderer.mainRenderTarget().height;
				if (solid && level != null && fw > 0 && fh > 0) {
					long sp = stack.ncalloc(16, 1, SOLID_BYTES);
					clip.getToAddress(sp);
					MemoryUtil.memCopy(f + 64, sp + 64, 12);
					MemoryUtil.memCopy(f + 80, sp + 80, 12);
					MemoryUtil.memCopy(f + 96, sp + 96, 12);
					RawMem.putInt(sp + 128, renderDistance);
					RawMem.putInt(sp + 132, level.getMinSectionY());
					RawMem.putInt(sp + 136, Math.min(64, level.getSectionsCount()));
					RawMem.putInt(sp + 140, OwnSolid.GRID);
					int ow = SOLID_WIDTH, oh = Math.max(1, Math.round(SOLID_WIDTH * (float) fh / fw));
					OwnNative.solidOcc(this.own, this.enc, sp, SOLID_BYTES, this.solid.buffer, ow, oh, renderDistance * 2 + 1);
				} else {
					OwnNative.solidOcc(this.own, this.enc, 0, 0, 0, 0, 0, 0);
				}
			}
			int tieReason = OwnTieGroups.CLOSE ? this.tieCloseFallback() : 0;
			// (OwnCullKeep: the last cull's lists again while they hold all this frame can show)
			boolean keepable = OwnCullKeep.ON && !(occ || FAT || quads || prefilter || graph || OwnSolid.ON);
			long fa = keepable ? MetalBridge.bufferAddress(fog.buffer()) : 0;
			float fogStart = fa == 0 ? 0 : RawMem.getFloat(fa + fog.offset() + 24), fogEnd = fa == 0 ? 0 : OwnFrag.sphereEnd(fa + fog.offset());
			double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z;
			int freeze = 0;
			if (keepable) {
				if (OwnCullKeep.FREEZE) {
					var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
					this.cullKeep.compare(clip, cx, cy, cz, renderDistance, this.listCap, nowMs, (int) fadeMs, fogStart, fogEnd, target.width, target.height);
					freeze = this.cullKeep.freeze(OwnFrag.freezeConfig(tieReason) != null && (this.frag == null || this.frag.tested || this.cullKeep.warming()));
				}
				this.cullKeep.frame(f, clip, cx, cy, cz);
			}
			OwnFrag.Config fc = freeze > 0 ? OwnFrag.freezeConfig(tieReason) : OwnFrag.config(occ || FAT || quads || prefilter, tieReason);
			// (hold: a frame with uocc whose lists the next few may draw again; not in the frames that make the frozen lists)
			boolean hold = keepable && freeze == 0 && OwnFrag.holdable(fc) && OwnFrag.sectionCull(fc);
			boolean keep = hold || keepable && fc != null && !fc.uocc() && OwnFrag.sectionCull(fc), kept = freeze == 3;
			float reach = 0, slack = 0;
			if (keep) {
				kept = (!hold || this.cullKeep.recent()) && this.cullKeep.holds(fc, f, cx, cy, cz, renderDistance, this.listCap, nowMs, (int) fadeMs, fa != 0, fogStart, fogEnd);
				if (!kept) reach = this.cullKeep.cull(fc, f, cx, cy, cz, renderDistance, this.listCap, nowMs, (int) fadeMs, fa != 0, fogStart, fogEnd, hold);
				if (!kept && hold) slack = this.cullKeep.slack(clip, Minecraft.getInstance().gameRenderer.mainRenderTarget().height);
			} else if (freeze < 2) {
				this.cullKeep.drop();
			}
			int cullCount = this.maxSlot + 1;
			if (!kept && CULL_LIST && !graph && OwnFrag.sectionCull(fc)) {
				cullCount = this.listSections(f, this.maskAddresses[k], renderDistance);
				RawMem.putInt(f + 124, 2);
			}
			if (fc != null) {
				if (this.frag == null) this.frag = new OwnFrag(this, this.ctx, this.enc, this.own);
				if (kept) this.frag.kept();
				else this.frag.cull(fc, f, CULL_FRAME_BYTES, this.tables[k], this.recBuffer, this.masks[k], cullCount, this.listCap, fog, nowMs, (int) fadeMs, renderDistance,
					clip, reach, slack, this.cullKeep.open);
			} else {
				// -Dmcopt.own.cullR: a thread per record (not with fat lists: their entries are built per section)
				int recThreads = CULL_R && !FAT ? this.recAlloc.capacity() : 0;
				OwnNative.cull(this.own, this.enc, f, CULL_FRAME_BYTES, this.tables[k], this.recBuffer, this.args, this.lists, this.masks[k], this.maxSlot + 1,
					this.prevVis, this.curVis, this.tested, occ ? this.visWords : 0, this.fat, recThreads);
			}
			// (the camera's occluders apply to this cull only: any later cull this frame, e.g. the shadow pass's, sees none)
			if (this.solid != null) OwnNative.solidOcc(this.own, this.enc, 0, 0, 0, 0, 0, 0);

			long u = stack.nmalloc(8, 8 * 8);
			RawMem.putLong(u, MetalBridge.useBuffer(this.encoder, projection.buffer()));
			RawMem.putLong(u + 8, projection.offset());
			RawMem.putLong(u + 16, MetalBridge.useBuffer(this.encoder, globals));
			RawMem.putLong(u + 24, 0);
			RawMem.putLong(u + 32, MetalBridge.useBuffer(this.encoder, terrain.buffer()));
			RawMem.putLong(u + 40, terrain.offset());
			RawMem.putLong(u + 48, MetalBridge.useBuffer(this.encoder, fog.buffer()));
			RawMem.putLong(u + 56, fog.offset());
			GpuTextureView light = Minecraft.getInstance().gameRenderer.lightmap();
			GpuSampler lightSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			long d = stack.ncalloc(16, 1, DRAW_FRAME_BYTES);
			RawMem.putInt(d + 4, fc != null ? nowMs : (int) (Util.getMillis() - this.baseMs));
			RawMem.putInt(d + 8, (int) fadeMs);
			if (CPU_CLIP) {
				RawMem.putInt(d + 12, 1);
				clip.getToAddress(d + 16);
			}
			long arena = this.arenaBuffer;
			boolean draw = true, fragSplit = false;
			if (prefilter) {
				this.drawPrefiltered(f, clip, d, arena, k, u, atlas, sampler, light, lightSampler, draw);
				return true;
			}
			if (quads) {
				this.quadsMesh = OwnFrag.QMESH;
				this.quadsKind = OwnFrag.quadsKind();
				this.drawQuads(f, clip, camera, d, arena, k, u, atlas, sampler, light, lightSampler, draw);
				return true;
			}
			if (fc != null) {
				fragSplit = this.frag.draw(fc, d, arena, this.tables[k], this.recBuffer, u, atlas, sampler, light, lightSampler, freeze >= 2, hold && kept);
				draw = false;  // (the base path's draws below are skipped)
			}
			int flat = LEVEL ? 8 : 0;
			boolean prepass = PREPASS;
			if (prepass && draw) this.drawList(1 | 256, d, arena, k, u, atlas, sampler, light, lightSampler);
			for (int list = 0; list < 2 && draw; list++) {
				this.drawList(list | flat | (prepass && list == 1 ? 512 : 0), d, arena, k, u, atlas, sampler, light, lightSampler);
			}
			boolean split = fragSplit;
			if (occ) {
				long o = stack.ncalloc(16, 1, OCC_FRAME_BYTES);
				clip.getToAddress(o);
				RawMem.putInt(o + 64, camera.blockPos.getX());
				RawMem.putInt(o + 68, camera.blockPos.getY());
				RawMem.putInt(o + 72, camera.blockPos.getZ());
				MemoryUtil.memCopy(f + 80, o + 80, 12);
				RawMem.putInt(o + 116, this.listCap);
				RawMem.putInt(o + 120, this.visWords);
				RawMem.putInt(o + 124, FAT ? 1 : 0);
				long hiz = stack.ncalloc(4, 8, 4);
				split = OwnNative.occ(this.own, this.enc, o, OCC_FRAME_BYTES, this.tables[k], this.recBuffer, this.args, this.lists, this.curVis, this.tested, hiz, this.fat, 0) == 1;
				if (split) {
					MetalBridge.restorePass(this.encoder);
					for (int list = 2; list < 4 && draw; list++) this.drawList(list | flat, d, arena, k, u, atlas, sampler, light, lightSampler);
				}
				long t = this.prevVis;
				this.prevVis = this.curVis;
				this.curVis = t;
			}
			if (split) MetalBridge.restorePass(this.encoder);
			else MetalBridge.reapplyPipeline(this.encoder);
		}
		return true;
	}

	/** -Dmcopt.own.int.visible: slots whose mesh has translucent units (kept by setSlot), and a scratch count. */
	private final java.util.BitSet tSlots = new java.util.BitSet();
	private int tSlotsVersion;
	private final int[] orderCount = new int[1];

	/**
	 * TCULL: how many units mesh m lists this frame, and whether they are its filtered version (m.tUse). The filtered version is the
	 * current order without the axis-aligned quads whose plane the camera is more than TCULL_EPS behind (the rasterizer's back-face
	 * cull drops those anyway; the kept quads keep vanilla's order, so blending is unchanged). It is valid while the camera stays in
	 * fBox: between the nearest axis-aligned planes on either side of where it was built (shrunk by TCULL_EPS), so no quad's facing
	 * can have changed. Otherwise (a resort, a plane crossed, a new slot) it is rebuilt here, from the camera of this frame. Old
	 * versions (order units and records) are freed after the frames in flight, so a frame's list always reads its own version.
	 */
	/** This frame's list entries of mesh m: units (instanced), or with TFLAT quads; TCULL picks the version. */
	/** TFRUSTUM: whether mesh m's translucent box (grown TFR_EPS), at slot's origin, is wholly outside a side plane of this frame's frustum. */
	private boolean tOutside(OwnMesh m, int slot, double cx, double cy, double cz) {
		float[] b = m.tBox;
		if (b == null || slot >= this.slotCap) return false;
		long sa = this.master + (long) slot * SECTION_BYTES;
		double ox = RawMem.getInt(sa) - cx, oy = RawMem.getInt(sa + 4) - cy, oz = RawMem.getInt(sa + 8) - cz;
		double x0 = ox + b[0] - TFR_EPS, y0 = oy + b[1] - TFR_EPS, z0 = oz + b[2] - TFR_EPS, x1 = ox + b[3] + TFR_EPS, y1 = oy + b[4] + TFR_EPS, z1 = oz + b[5] + TFR_EPS;
		float[] p = this.tFrPlanes;
		for (int j = 0; j < 16; j += 4) {
			double a = p[j], bb = p[j + 1], c = p[j + 2];
			if (a * (a > 0 ? x1 : x0) + bb * (bb > 0 ? y1 : y0) + c * (c > 0 ? z1 : z0) + p[j + 3] < 0) return true;
		}
		return false;
	}

	private int tCount(OwnMesh m, int slot, double cx, double cy, double cz) {
		int units = TCULL ? this.tcull(m, slot, cx, cy, cz) : m.tRecCount;
		if (!TFLAT) return units;
		Layer t = m.layers[2];
		if (m.tRecCount == 0 || t == null) return 0;
		return TCULL && m.tUse ? m.fKept : t.quadCount;
	}

	/** TFLAT: mesh m's entries for the version tCount picked (built once per version): unit record << 6 | quad, in order. */
	private long tEntries(OwnMesh m) {
		boolean filtered = TCULL && m.tUse;
		if (filtered ? m.eFiltN >= 0 : m.eFull != 0) return filtered ? m.eFilt : m.eFull;
		int n = filtered ? m.fKept : m.layers[2].quadCount, first = filtered ? m.fRec : m.tRecStart;
		long e = MemoryUtil.nmemAlloc(Math.max(4L, 4L * n));
		for (int q = 0; q < n; q++) RawMem.putInt(e + 4L * q, (first + q / RUN) << 6 | q % RUN);
		if (filtered) {
			m.eFilt = e;
			m.eFiltN = n;
		} else {
			m.eFull = e;
			m.eFullN = n;
		}
		return e;
	}

	private long tIdx;
	private int tIdxQuads;

	/** TFLAT: the static u32 index buffer for at least quads quads (4q, 4q+1, 4q+2, 4q+2, 4q+3, 4q: vanilla's quad triangles). */
	private long tIndices(int quads) {
		if (quads > this.tIdxQuads || this.tIdx == 0) {
			int cap = Math.max(1 << 16, Integer.highestOneBit(Math.max(1, quads)) * 2);
			long old = this.tIdx;
			if (old != 0) this.later(() -> OwnNative.release(old));
			this.tIdx = OwnNative.buffer(this.ctx, 24L * cap, true);
			long a = OwnNative.contents(this.tIdx);
			for (int q = 0; q < cap; q++, a += 24) {
				int b = 4 * q;
				RawMem.putInt(a, b);
				RawMem.putInt(a + 4, b + 1);
				RawMem.putInt(a + 8, b + 2);
				RawMem.putInt(a + 12, b + 2);
				RawMem.putInt(a + 16, b + 3);
				RawMem.putInt(a + 20, b);
			}
			this.tIdxQuads = cap;
		}
		return this.tIdx;
	}

	private int tcull(OwnMesh m, int slot, double cx, double cy, double cz) {
		m.tUse = false;
		Layer t = m.layers[2];
		if (m.tRecCount == 0 || t == null || m.tFace == null || m.permStart < 0) return m.tRecCount;
		long sa = this.master + (long) slot * SECTION_BYTES;
		double x = cx - RawMem.getInt(sa), y = cy - RawMem.getInt(sa + 4), z = cz - RawMem.getInt(sa + 8);
		double[] box = m.fBox;
		boolean inside = m.fFor == m.permStart && m.fSlot == slot && x > box[0] && y > box[1] && z > box[2] && x < box[3] && y < box[4] && z < box[5];
		if (!inside) this.refilter(m, t, slot, x, y, z);
		if (m.fRec == -1) return m.tRecCount;
		m.tUse = true;
		return m.fRecCount;
	}

	private void refilter(OwnMesh m, Layer t, int slot, double x, double y, double z) {
		// the old version goes after the frames in flight
		if (m.fPerm >= 0) this.freeUnitsLater(m.fPerm, m.fPermUnits);
		if (m.fRec >= 0) {
			int r0 = m.fRec, rn = m.fRecCount;
			this.later(() -> this.recAlloc.free(r0, rn));
		}
		if (m.fSort >= 0) {
			this.freeUnitsLater(m.fSort, Math.max(1, m.fSortUnits));
			m.fSort = -1;
		}
		if (m.fsRec >= 0) {
			int r0 = m.fsRec, rn = m.fRecCount;
			this.later(() -> this.recAlloc.free(r0, rn));
			m.fsRec = -1;
		}
		m.fPerm = -1;
		m.fRec = -1;
		m.fRecCount = 0;
		m.fKept = 0;
		if (m.eFilt != 0) {
			MemoryUtil.nmemFree(m.eFilt);
			m.eFilt = 0;
		}
		m.eFiltN = -1;
		m.fFor = m.permStart;
		m.fSlot = slot;
		int n = t.quadCount;
		byte[] face = m.tFace;
		float[] plane = m.tPlane;
		double[] cam = {x, y, z};
		double[] box = m.fBox;
		box[0] = box[1] = box[2] = Double.NEGATIVE_INFINITY;
		box[3] = box[4] = box[5] = Double.POSITIVE_INFINITY;
		boolean[] drop = new boolean[n];
		int kept = n;
		for (int q = 0; q < n; q++) {
			int b = face[q];
			if (b >= 6) continue;
			int a = b >> 1;
			double p = plane[q], d = cam[a] - p;
			// the box: between the nearest planes on either side (any facing: crossing one changes some quad's facing)
			if (d > 0) box[a] = Math.max(box[a], p + TCULL_EPS);
			else box[3 + a] = Math.min(box[3 + a], p - TCULL_EPS);
			// a + face is seen from cam > plane; a - face from cam < plane
			if ((b & 1) == 0 ? d < -TCULL_EPS : d > TCULL_EPS) {
				drop[q] = true;
				kept--;
			}
		}
		if (kept == n) return;  // (nothing to leave out: the full order's units, until the camera leaves the box)
		// the kept quads in the current order, then their units' records (fresh: a frame in flight keeps reading the old ones)
		int units = permUnits(Math.max(1, kept)), perm = this.allocLocked(units);
		try {
			long src = this.arenaAddress + (long) m.permStart * ARENA_QUAD, dst = this.arenaAddress + (long) perm * ARENA_QUAD;
			int k = 0;
			for (int i = 0; i < n; i++) {
				int q = RawMem.getInt(src + 4L * i);
				if (q >= 0 && q < n && drop[q]) continue;
				RawMem.putInt(dst + 4L * k++, q);
			}
		} finally {
			this.arenaLock.readLock().unlock();
		}
		m.fPerm = perm;
		m.fPermUnits = units;
		m.fKept = kept;
		int rc = (kept + RUN - 1) / RUN;
		if (rc == 0) {
			// (every quad faces away: no units at all; the order units stay allocated as the version's)
			m.fRec = -2;
			m.fRecCount = 0;
			return;
		}
		int start = this.allocRecs(rc);
		if (TS_BUILD) {
			// (tsorted: the kept quads copied in order, their own units)
			m.fSort = this.sortedCopy(t.quadStart, perm, kept, n);
			m.fSortUnits = kept;
			m.fsRec = this.allocRecs(rc);
			writeSortedRecs(this.recAddress + (long) m.fsRec * REC_BYTES, rc, kept, m.fSort, slot);
		}
		long a = this.recAddress + (long) start * REC_BYTES;
		for (int i = 0; i < rc; i++, a += REC_BYTES) {
			int c = Math.min(RUN, kept - i * RUN);
			RawMem.putInt(a, perm * (ARENA_QUAD / 4) + i * RUN);
			RawMem.putInt(a + 4, slot);
			RawMem.putInt(a + 8, (c - 1) | 6 << 6 | 2 << 9);
			RawMem.putInt(a + 12, t.quadStart);
			RawMem.putInt(a + 16, 0);
			RawMem.putInt(a + 20, 255 | 255 << 8 | 255 << 16);
			RawMem.putInt(a + 24, -1);
			RawMem.putInt(a + 28, 0);
		}
		m.fRec = start;
		m.fRecCount = rc;
	}

	/** n records (the record buffer grown as buildRecords does). */
	private int allocRecs(int n) {
		int start = this.recAlloc.alloc(n);
		if (start < 0) {
			this.growRecs(Math.max(this.recAlloc.capacity() * 2, this.recAlloc.capacity() + n * 2));
			start = this.recAlloc.alloc(n);
		}
		return start;
	}

	/** Translucent instance lists (one per frame slot, CPU-written) and their draws' arguments (20 bytes per slot). */
	private final long[] tLists = new long[FRAMES], tListAddresses = new long[FRAMES];
	private int tListCap;
	private long tArgs, tArgsAddress;


	public boolean drawTranslucent(CameraRenderState camera, long fadeMs, GpuSampler sampler, GpuTextureView atlas, List<SectionRenderDispatcher.RenderSection> visible) {
		if (!TRANSLUCENT || !MetalBridge.inRenderPass(this.encoder)) return false;
		int k = (int) (this.frame % FRAMES);
		GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer(), fog = RenderSystem.getShaderFog();
		GpuBuffer globals = RenderSystem.getGlobalSettingsUniform();
		if (projection == null || fog == null || globals == null) return false;
		int n = 0;
		// -Dmcopt.own.int.visible: only the visible slots with translucent units, in the same far-to-near order (OwnVisible)
		int[] order = null;
		int orderCount = 0;
		if (OwnVisible.ON) {
			order = OwnVisible.visibleSlotsReversed(this.tSlots, this.tSlotsVersion, this.orderCount);
			orderCount = this.orderCount[0];
		}
		double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z;
		long fpa = this.tFrNow ? MetalBridge.bufferAddress(projection.buffer()) : 0;
		// (TFRUSTUM needs the projection buffer the draw binds: vanilla's level projection carries view bobbing, hurt tilt and the
		// nausea skew, which camera.projectionMatrix doesn't; unreadable, the frame lists every section)
		if (fpa == 0) this.tFrNow = false;
		if (this.tFrNow) {
			// (TFRUSTUM: the side planes of the clip matrix the draw below uses, normalized: inside when x . p + w >= 0)
			Matrix4f fp = new Matrix4f().setFromAddress(fpa + projection.offset());
			Matrix4f fc = fp.mul(camera.viewRotationMatrix);
			Vector4f fv = new Vector4f();
			int[] fps = {Matrix4fc.PLANE_NX, Matrix4fc.PLANE_PX, Matrix4fc.PLANE_NY, Matrix4fc.PLANE_PY};
			for (int j = 0; j < 4; j++) {
				fc.frustumPlane(fps[j], fv);
				this.tFrPlanes[j * 4] = fv.x;
				this.tFrPlanes[j * 4 + 1] = fv.y;
				this.tFrPlanes[j * 4 + 2] = fv.z;
				this.tFrPlanes[j * 4 + 3] = fv.w;
			}
		}
		if (order != null) {
			for (int j = 0; j < orderCount; j++) {
				OwnMesh m = this.slotMesh[order[j]];
				if (m != null && !(m.tOut = this.tFrNow && this.tOutside(m, order[j], cx, cy, cz))) n += this.tCount(m, order[j], cx, cy, cz);
			}
		} else {
			for (int i = visible.size() - 1; i >= 0; i--) {
				int slot = visible.get(i).index;
				OwnMesh m = slot < this.slotCap ? this.slotMesh[slot] : null;
				if (m != null && !(m.tOut = this.tFrNow && this.tOutside(m, slot, cx, cy, cz))) n += this.tCount(m, slot, cx, cy, cz);
			}
		}
		int entry = FAT ? 32 : 4;
		if (n > this.tListCap || this.tArgs == 0) {
			int cap = Math.max(1024, Integer.highestOneBit(Math.max(1, n)) * 2);
			for (int i = 0; i < FRAMES; i++) {
				long old = this.tLists[i];
				if (old != 0) this.later(() -> OwnNative.release(old));
				this.tLists[i] = OwnNative.buffer(this.ctx, (long) cap * entry, true);
				this.tListAddresses[i] = OwnNative.contents(this.tLists[i]);
			}
			this.tListCap = cap;
			if (this.tArgs == 0) {
				this.tArgs = OwnNative.buffer(this.ctx, FRAMES * 64L, true);
				this.tArgsAddress = OwnNative.contents(this.tArgs);
			}
		}
		long out = this.tListAddresses[k];
		int at = 0;
		// (thalf: the split after the last section not lean-eligible; the fog start and now as frag_cull reads them)
		int tSplit = 0, tNowMs = (int) (Util.getMillis() - this.baseMs);
		float tRdStart = 0;
		if (this.tHalfNow) {
			long fa = MetalBridge.bufferAddress(fog.buffer());
			if (fa != 0) tRdStart = RawMem.getFloat(fa + fog.offset() + 24);
		}
		for (int i = order != null ? orderCount - 1 : visible.size() - 1; i >= 0; i--) {
			int slot = order != null ? order[orderCount - 1 - i] : visible.get(i).index;
			OwnMesh m = slot < this.slotCap ? this.slotMesh[slot] : null;
			if (m == null || m.tRecCount == 0) continue;
			if (this.tFrNow && m.tOut) continue;
			if (TFLAT) {
				// (a quad entry each, copied from the mesh's entries of the version tCount picked)
				long e = this.tEntries(m);
				int c = TCULL && m.tUse ? m.eFiltN : m.eFullN;
				if (c > 0) MemoryUtil.memCopy(e, out + (long) at * 4, (long) c * 4);
				at += c;
				continue;
			}
			// (TCULL: the filtered version's units when the camera is inside its box, as tcull decided in the counting pass; tsorted: the
			// version's sorted copy's units)
			boolean filtered = TCULL && m.tUse;
			int units = filtered ? m.fRecCount : m.tRecCount, first = filtered ? m.fRec : m.tRecStart;
			if (this.tSortedNow) first = filtered ? (m.fsRec >= 0 ? m.fsRec : first) : (m.sRecStart >= 0 ? m.sRecStart : first);
			if (this.tHalfNow && units > 0) {
				// lean: faded in and the section box wholly inside the render-distance fog start (frag_cull's rule, on the CPU); the list's
				// nearest run of such sections is drawn lean, everything before it rich (one split: the order is kept)
				long sa = this.master + (long) slot * SECTION_BYTES;
				boolean lean = tNowMs - RawMem.getInt(sa + 12) >= fadeMs;
				if (lean) {
					double ox = RawMem.getInt(sa) - cx, oy = RawMem.getInt(sa + 4) - cy, oz = RawMem.getInt(sa + 8) - cz;
					double mx = Math.max(Math.abs(ox), Math.abs(ox + 16)), my = Math.max(Math.abs(oy), Math.abs(oy + 16)), mz = Math.max(Math.abs(oz), Math.abs(oz + 16));
					lean = (SPHERE_FOG ? Math.sqrt(mx * mx + my * my + mz * mz) : Math.max(Math.sqrt(mx * mx + mz * mz), my)) + 1.0 < tRdStart;
				}
				if (!lean) tSplit = at + units;
			}
			for (int r = 0; r < units; r++, at++) {
				int rec = first + r;
				if (FAT) {
					long e = out + (long) at * 32, ra = this.recAddress + (long) rec * REC_BYTES, sa = this.master + (long) slot * SECTION_BYTES;
					RawMem.putInt(e, RawMem.getInt(ra));
					RawMem.putInt(e + 4, RawMem.getInt(ra + 8));
					RawMem.putInt(e + 8, RawMem.getInt(sa));
					RawMem.putInt(e + 12, RawMem.getInt(sa + 4));
					RawMem.putInt(e + 16, RawMem.getInt(sa + 8));
					RawMem.putInt(e + 20, RawMem.getInt(sa + 12));
					RawMem.putInt(e + 24, RawMem.getInt(ra + 12));
					RawMem.putInt(e + 28, 0);
				} else {
					RawMem.putInt(out + (long) at * 4, rec);
				}
			}
		}
		long args = this.tArgsAddress + k * 64L;
		// (thalf: the rich part [0, split) here, the lean part [split, at) at +32)
		boolean leanPart = this.tHalfNow && !TFLAT && tSplit < at;
		int richN = leanPart ? tSplit : at;
		RawMem.putInt(args, TFLAT ? at * 6 : RUN * 6);
		RawMem.putInt(args + 4, TFLAT ? (at > 0 ? 1 : 0) : richN);
		RawMem.putInt(args + 32, RUN * 6);
		RawMem.putInt(args + 36, at - richN);
		RawMem.putInt(args + 40, 0);
		RawMem.putInt(args + 44, 0);
		RawMem.putInt(args + 48, 0);
		RawMem.putInt(args + 8, 0);
		RawMem.putInt(args + 12, 0);
		RawMem.putInt(args + 16, 0);
		if (at == 0) return true;
		Matrix4f proj = new Matrix4f();
		long pa = MetalBridge.bufferAddress(projection.buffer());
		if (pa != 0) proj.setFromAddress(pa + projection.offset());
		else proj.set(camera.projectionMatrix);
		Matrix4fc view = camera.viewRotationMatrix;
		Matrix4f clip = new Matrix4f(proj).mul(view);
		GpuBufferSlice terrain = RenderSystem.getDynamicUniforms().writeTerrainTransform(new Matrix4f(view), atlas.getWidth(0), atlas.getHeight(0));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long u = stack.nmalloc(8, 8 * 8);
			RawMem.putLong(u, MetalBridge.useBuffer(this.encoder, projection.buffer()));
			RawMem.putLong(u + 8, projection.offset());
			RawMem.putLong(u + 16, MetalBridge.useBuffer(this.encoder, globals));
			RawMem.putLong(u + 24, 0);
			RawMem.putLong(u + 32, MetalBridge.useBuffer(this.encoder, terrain.buffer()));
			RawMem.putLong(u + 40, terrain.offset());
			RawMem.putLong(u + 48, MetalBridge.useBuffer(this.encoder, fog.buffer()));
			RawMem.putLong(u + 56, fog.offset());
			GpuTextureView light = Minecraft.getInstance().gameRenderer.lightmap();
			GpuSampler lightSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			long d = stack.ncalloc(16, 1, DRAW_FRAME_BYTES);
			RawMem.putInt(d + 4, (int) (Util.getMillis() - this.baseMs));
			RawMem.putInt(d + 8, (int) fadeMs);
			if (CPU_CLIP) {
				RawMem.putInt(d + 12, 1);
				clip.getToAddress(d + 16);
			}
			// (thalf: half colour (K_HALF 1 << 18) on both parts, lean (K_LEAN 1 << 19) on the second)
			int half = this.tHalfNow ? 1 << 18 : 0;
			if (richN > 0 || !leanPart)
				OwnNative.draw(this.own, this.enc, 3 | half | OwnFrag.tKind(), d, DRAW_FRAME_BYTES, this.arenaBuffer, this.tables[k], this.recBuffer, this.tLists[k], this.tArgs, k * 64L, u,
					MetalBridge.viewHandle(atlas), MetalBridge.samplerHandle(sampler), MetalBridge.viewHandle(light), MetalBridge.samplerHandle(lightSampler),
					TFLAT ? this.tIndices(at) : 0);
			if (leanPart || this.tHalfNow && !this.tLeanWarm) {
				// (the lean pipeline is made on its first draw: the first half frame draws it, with no instances if there is no lean part,
				// so its compile can't land mid-flight)
				this.tLeanWarm = true;
				RawMem.putInt(d, richN);  // (DrawFrame.listBase: the lean part's first entry)
				OwnNative.draw(this.own, this.enc, 3 | half | 1 << 19 | OwnFrag.tKind(), d, DRAW_FRAME_BYTES, this.arenaBuffer, this.tables[k], this.recBuffer, this.tLists[k], this.tArgs,
					k * 64L + 32, u, MetalBridge.viewHandle(atlas), MetalBridge.samplerHandle(sampler), MetalBridge.viewHandle(light), MetalBridge.samplerHandle(lightSampler), 0);
			}
		}
		MetalBridge.reapplyPipeline(this.encoder);
		return true;
	}

	/** The prefiltered frame (PREFILTER): the quads that can make a fragment, drawn from region 0's index lists. */
	private void drawPrefiltered(long f, Matrix4f clip, long d, long arena, int k, long u, GpuTextureView atlas, GpuSampler sampler, GpuTextureView light,
		GpuSampler lightSampler, boolean draw) {
		synchronized (this.quadAlloc) {
			this.ensureQuadOwner(Math.max(1, quadIds(this.quadAlloc.capacity())));
		}
		this.ensureQuadIndices();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long q = stack.ncalloc(16, 1, QUAD_FRAME_BYTES);
			clip.getToAddress(q);
			MemoryUtil.memCopy(f + 64, q + 64, 12);
			MemoryUtil.memCopy(f + 80, q + 80, 12);
			RawMem.putInt(q + 96, Minecraft.getInstance().gameRenderer.mainRenderTarget().width);
			RawMem.putInt(q + 100, Minecraft.getInstance().gameRenderer.mainRenderTarget().height);
			RawMem.putInt(q + 116, this.qcap);
			RawMem.putInt(q + 120, RUN);
			RawMem.putInt(q + 124, COMPACT ? 1 : 0);
			RawMem.putInt(q + 128, this.listCap);
			RawMem.putInt(q + 152, QUADS_LIST ? 1 : 0);
			OwnNative.quadsPre(this.own, this.enc, q, QUAD_FRAME_BYTES, this.tables[k], this.recBuffer, this.args, this.tested, this.qIdx, this.qArgs, arena);
			for (int list = 0; list < 2 && draw; list++) this.drawQuadList(list, d, arena, k, u, atlas, sampler, light, lightSampler);
		}
		MetalBridge.reapplyPipeline(this.encoder);
	}

	/** The per-quad path's frame (QUADS): phase A, the split, phase B. */
	private void drawQuads(long f, Matrix4f clip, CameraRenderState camera, long d, long arena, int k, long u, GpuTextureView atlas, GpuSampler sampler,
		GpuTextureView light, GpuSampler lightSampler, boolean draw) {
		this.ensureQuadOwner(1);
		synchronized (this.quadAlloc) {
			this.ensureQuadOwner(quadIds(this.quadAlloc.capacity()));
		}
		this.ensureQuadIndices();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long q = stack.ncalloc(16, 1, QUAD_FRAME_BYTES);
			clip.getToAddress(q);
			MemoryUtil.memCopy(f + 64, q + 64, 12);
			MemoryUtil.memCopy(f + 80, q + 80, 12);
			RawMem.putInt(q + 116, this.qcap);
			RawMem.putInt(q + 120, RUN);
			RawMem.putInt(q + 124, COMPACT ? 1 : 0);
			RawMem.putInt(q + 128, this.listCap);
			// (RING: each frame continues the bits of two frames back, two interleaved chains; frame / 2 keeps every chain's
			// 1-in-4 re-test going through all four phases)
			RawMem.putInt(q + 132, (int) (RING ? this.frame >> 1 : this.frame));
			RawMem.putInt(q + 140, QUADS_COARSE);
			RawMem.putInt(q + 144, QUADS_UNIT_STAGGER ? 1 : 0);
			RawMem.putInt(q + 148, QUADS_UNITS ? 1 : 0);
			RawMem.putInt(q + 152, QUADS_LIST ? 1 : 0);
			RawMem.putInt(q + 156, QUADS_BOX ? 1 : 0);
			RawMem.putInt(q + 164, Boolean.getBoolean("mcopt.own.quads.flat") ? 1 : 0);
			RawMem.putInt(q + 168, Boolean.getBoolean("mcopt.own.quads.centre") ? 1 : 0);
			RawMem.putInt(q + 176, Boolean.getBoolean("mcopt.own.quads.gate") ? 1 : 0);
			RawMem.putInt(q + 180, Boolean.getBoolean("mcopt.own.quads.alu") ? 1 : 0);
			RawMem.putInt(q + 184, QUADS_FATT ? 1 : 0);
			RawMem.putInt(q + 188, Boolean.getBoolean("mcopt.own.quads.lazy") ? 1 : 0);
			RawMem.putInt(q + 172, this.quadsMesh ? 1 : 0);  // (OwnFrag.QMESH)
			OwnNative.quadsA(this.own, this.enc, q, QUAD_FRAME_BYTES, this.recBuffer, this.args, this.tested, this.qPrev, this.qCur, this.qWords, this.qIdx,
				this.qArgs, this.fat);
			for (int i = 0; i < 2 && draw; i++) this.drawQuadList(i, d, arena, k, u, atlas, sampler, light, lightSampler);
			boolean split = OwnNative.quadsB(this.own, this.enc, q, QUAD_FRAME_BYTES, this.tables[k], this.recBuffer, this.args, this.tested, this.qPrev, this.qCur,
				this.qIdx, this.qArgs, arena, QUADS_BOX ? this.quadBox : 0, this.fat) == 1;
			if (split) {
				MetalBridge.restorePass(this.encoder);
				for (int i = 2; i < 4 && draw; i++) this.drawQuadList(i, d, arena, k, u, atlas, sampler, light, lightSampler);
				if (!RING) {
					long t = this.qPrev;
					this.qPrev = this.qCur;
					this.qCur = t;
				}
				MetalBridge.restorePass(this.encoder);
			} else {
				MetalBridge.reapplyPipeline(this.encoder);
			}
		}
	}

	private void drawQuadList(int list, long d, long arena, int k, long u, GpuTextureView atlas, GpuSampler sampler, GpuTextureView light, GpuSampler lightSampler) {
		// (cutfirst: cutout before solid, solid with a strict depth test so cutout keeps winning its ties with it)
		int greater = 0;
		// (OwnFrag.QMESH: the list by mesh shading; its count and start are read from qArgs by list number, its dispatch at qArgs 128 + list * 12)
		if (this.quadsMesh) RawMem.putInt(d, list);
		OwnNative.draw(this.own, this.enc, (list & 1) | 128 | greater | (QUADS_LIST ? 1 << 20 : 0) | this.quadsKind | OwnFrag.qmeshKind(this.quadsMesh), d, DRAW_FRAME_BYTES, arena,
			this.tables[k], this.recBuffer, this.quadOwner, this.qArgs, this.quadsMesh ? 128 + list * 12L : list * 20L, u,
			MetalBridge.viewHandle(atlas), MetalBridge.samplerHandle(sampler), MetalBridge.viewHandle(light), MetalBridge.samplerHandle(lightSampler), this.qIdx);
	}

	private void drawList(int list, long d, long arena, int k, long u, GpuTextureView atlas, GpuSampler sampler, GpuTextureView light, GpuSampler lightSampler) {
		RawMem.putInt(d, (list & 3) * this.listCap);
		int kind = ((list & 4) != 0 ? 2 : (list & 8) != 0 ? 4 + (list & 1) : list & 1) | (list >> 4 & 3) << 4;
		if ((list & 256) != 0) kind = 6;          // the cutout depth pre-pass
		if ((list & 512) != 0) kind |= 64;        // cutout colour after it: depth EQUAL
		OwnNative.draw(this.own, this.enc, kind, d, DRAW_FRAME_BYTES, arena, this.tables[k], this.recBuffer, FAT ? this.fat : this.lists, this.args, (list & 3) * 20L, u,
			MetalBridge.viewHandle(atlas), MetalBridge.samplerHandle(sampler), MetalBridge.viewHandle(light), MetalBridge.samplerHandle(lightSampler));
	}

	/** The pyramid / unit-test flags in the native globals (OwnNative.setHizTiled). */
	static void applyNativeFlags() {
		OwnNative.setHizTiled(Boolean.getBoolean("mcopt.own.hizTile"), (Boolean.getBoolean("mcopt.own.hizTop")),
			(Boolean.getBoolean("mcopt.own.hizGather")));
	}

}
