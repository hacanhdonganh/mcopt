package mcopt.metal.own;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.invoke.MethodHandle;
import mcopt.metal.MetalBridge;
import mcopt.metal.cpu.RawMem;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Downcalls into mcown.m. Pointers cross as longs, as everywhere in the backend. */
final class OwnNative {
	private static final Linker LINKER = Linker.nativeLinker();

	private static final MethodHandle TL_RESTART = fn("mc_tl_restart", false, JAVA_INT, JAVA_LONG, JAVA_INT);
	private static final MethodHandle NEW = fn("mco_new", false, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT);
	private static final MethodHandle BUFFER = fn("mco_buffer", false, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle CONTENTS = fn("mco_contents", true, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle RELEASE = fn("mco_release", false, null, JAVA_LONG);
	private static final MethodHandle CULL = fn("mco_cull", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT);
	private static final MethodHandle OCC = fn("mco_occ", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle DRAW = fn("mco_draw", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle QUADS_A = fn("mco_quads_a", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle QUADS_B = fn("mco_quads_b", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG);

	private static final MethodHandle SOLID_OCC = fn("mco_solid_occ", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT);
	private static final MethodHandle QUADS_PRE = fn("mco_quads_pre", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle HIZ_TILED = fn("mco_set_hiz_tiled", false, null, JAVA_INT);
	private static final MethodHandle BUFFER_READY = fn("mco_buffer_ready", false, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle BUFFER_MAPPED = fn("mco_buffer_mapped", false, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle SPLIT = fn("mco_split", false, JAVA_INT, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle FRAG_OCC = fn("mco_frag_occ", false, JAVA_INT, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle FRAG_MASKS = fn("mco_frag_masks", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle FRAG_TIE_RING = fn("mco_frag_tie_ring", false, null, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle FRAG_CLEAR = fn("mco_frag_clear", false, null, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle FRAG_UOCC_BUFFERS = fn("mco_frag_uocc_buffers", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle FRAG_A1_EXACT = fn("mco_frag_a1_exact", false, null, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
	private static final MethodHandle FRAG_EXACT_MASK = fn("mco_frag_exact_mask", false, null, JAVA_LONG, JAVA_INT, JAVA_INT);
	private static final MethodHandle FRAG_UOCC = fn("mco_frag_uocc", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT);
	private static final MethodHandle FRAG_CULL = fn("mco_frag_cull", false, null, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);

	private OwnNative() {
	}

	private static MethodHandle fn(String name, boolean critical, MemoryLayout result, MemoryLayout... args) {
		FunctionDescriptor d = result == null ? FunctionDescriptor.ofVoid(args) : FunctionDescriptor.of(result, args);
		var symbol = MetalBridge.library().find(name).orElseThrow(() -> new IllegalStateException("missing native symbol " + name));
		return critical ? LINKER.downcallHandle(symbol, d, Linker.Option.critical(false)) : LINKER.downcallHandle(symbol, d);
	}

	private static RuntimeException rethrow(Throwable t) {
		if (t instanceof RuntimeException r) return r;
		if (t instanceof Error e) throw e;
		return new IllegalStateException(t);
	}

	static long create(long ctx, String source, boolean compact, boolean fat, boolean cpuClip) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long err = stack.nmalloc(1, 16384);
			RawMem.putByte(err, (byte) 0);
			long src = MemoryUtil.memAddress(MemoryUtil.memUTF8(source));
			long own;
			try {
				own = (long) NEW.invokeExact(ctx, src, compact ? 1 : 0, fat ? 1 : 0, cpuClip ? 1 : 0, err, 16384);
			} catch (Throwable t) {
				throw rethrow(t);
			} finally {
				MemoryUtil.nmemFree(src);
			}
			if (own == 0) throw new IllegalStateException(MemoryUtil.memUTF8(err));
			return own;
		}
	}

	/** As buffer(size, 1) for a large one made while frames are drawn: its pages made and wired here (resting pauseUs per MB), not by the next commit. Any thread. */
	static long mappedBuffer(long ctx, long size, int pauseUs) {
		try {
			long b = (long) BUFFER_MAPPED.invokeExact(ctx, size, pauseUs);
			if (b == 0) return buffer(ctx, size, 1);
			LIVE.put(b, size);
			LIVE_BYTES.addAndGet(size);
			return b;
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static long buffer(long ctx, long size, boolean shared) {
		return buffer(ctx, size, shared ? 1 : 0);
	}

	/** kind: 0 private tracked, 1 shared untracked, 2 shared tracked. */
	static long buffer(long ctx, long size, int kind) {
		if (!READY.isEmpty()) {
			java.util.Queue<Long> q = READY.get(size << 2 | kind);
			Long b = q == null ? null : q.poll();
			if (b != null) return b;
		}
		try {
			long b = (long) BUFFER.invokeExact(ctx, size, kind);
			if (b != 0) {
				LIVE.put(b, size);
				LIVE_BYTES.addAndGet(size);
			}
			return b;
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** Buffers made by prepare for buffer() to hand out, by size << 2 | kind. */
	private static final java.util.concurrent.ConcurrentHashMap<Long, java.util.Queue<Long>> READY = new java.util.concurrent.ConcurrentHashMap<>();

	/** Makes the buffer that a later buffer(ctx, size, kind) returns, already resident: on a background thread, so that no frame waits. */
	static void prepare(long ctx, long size, int kind) {
		try {
			long b = (long) BUFFER_READY.invokeExact(ctx, size, kind);
			if (b == 0) return;
			LIVE.put(b, size);
			LIVE_BYTES.addAndGet(size);
			READY.computeIfAbsent(size << 2 | kind, k -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(b);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** Releases the prepared buffers nobody asked for (no prepare running). */
	static void dropPrepared() {
		for (java.util.Queue<Long> q : READY.values()) {
			for (Long b; (b = q.poll()) != null; ) release(b);
		}
		READY.clear();
	}

	/** Our live Metal buffers (handle -> bytes) and their total: the reset log's accounting (OwnTerrain.disposeAll). */
	private static final java.util.concurrent.ConcurrentHashMap<Long, Long> LIVE = new java.util.concurrent.ConcurrentHashMap<>();
	private static final java.util.concurrent.atomic.AtomicLong LIVE_BYTES = new java.util.concurrent.atomic.AtomicLong();

	static long liveBufferBytes() {
		return LIVE_BYTES.get();
	}

	static int liveBuffers() {
		return LIVE.size();
	}

	static long contents(long buffer) {
		try {
			return (long) CONTENTS.invokeExact(buffer);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void release(long obj) {
		Long n = LIVE.remove(obj);
		if (n != null) LIVE_BYTES.addAndGet(-n);
		try {
			RELEASE.invokeExact(obj);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void cull(long own, long enc, long frame, int frameLength, long sections, long recs, long args, long lists, long mask, int sectionCount,
		long prevVis, long curVis, long tested, int visWords, long fat) {
		cull(own, enc, frame, frameLength, sections, recs, args, lists, mask, sectionCount, prevVis, curVis, tested, visWords, fat, 0);
	}

	/** recThreads > 0: the cull a thread per record over [0, recThreads) (own_cull_r). */
	static void cull(long own, long enc, long frame, int frameLength, long sections, long recs, long args, long lists, long mask, int sectionCount,
		long prevVis, long curVis, long tested, int visWords, long fat, int recThreads) {
		try {
			CULL.invokeExact(own, enc, frame, frameLength, sections, recs, args, lists, mask, sectionCount, prevVis, curVis, tested, visWords, fat, recThreads);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** Phase B (mcown.m mco_occ): 1 done, 0 nothing to split. hiz receives 5 ints: depth w, h, pyramid mip 0 w, h, mips. */
	static int occ(long own, long enc, long frame, int frameLength, long sections, long recs, long args, long lists, long curVis, long tested, long hiz,
		long fat, int stage) {
		try {
			return (int) OCC.invokeExact(own, enc, frame, frameLength, sections, recs, args, lists, curVis, tested, hiz, fat, stage);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** The frag variants' classified cull (mcown.m mco_frag_cull). */
	private static final MethodHandle PRE_COMMIT = fn("mco_pre_commit", false, null, JAVA_LONG);
	private static final MethodHandle TL_A1SPLIT_REQ = fn("mco_tl_a1split_req", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT);
	private static final MethodHandle TL_A1SPLIT_WRITTEN = fn("mco_tl_a1split_written", false, JAVA_INT, JAVA_LONG);
	private static final MethodHandle TL_RESTART_OK = fn("mc_tl_restart_ok", false, JAVA_INT, JAVA_LONG);
	private static final MethodHandle ANIM_COPY_MIPS = fn("mco_anim_copy_mips", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle ANIM_BLIT_MIPS = fn("mco_anim_blit_mips", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
	private static final MethodHandle ANIM_KERNEL_READY = fn("mco_anim_kernel_ready", false, JAVA_INT, JAVA_LONG);
	private static final MethodHandle ANIM_COPY = fn("mco_anim_copy", false, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT);

	/** AnimOnePass's copies as blits (mcown.m mco_anim_blit_mips): same rects as animCopyMips, one blit encoder, no ShaderWrite needed. */
	/** AnimOnePass's preflight: whether the compute copy's kernel is available (mcown.m mco_anim_kernel_ready). */
	static boolean animKernelReady(long own) {
		try {
			return (int) ANIM_KERNEL_READY.invokeExact(own) != 0;
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static boolean animBlitMips(long own, long enc, long src, long dst, long rects, int count) {
		int r;
		try {
			r = (int) ANIM_BLIT_MIPS.invokeExact(own, enc, src, dst, rects, count);
		} catch (Throwable t) {
			throw rethrow(t);
		}
		return r != 0;
	}

	/** AnimOnePass's copies (mcown.m mco_anim_copy_mips): count rects (7 ints each, sorted by mip) from the scratch into dst's mips, one encoder. */
	static boolean animCopyMips(long own, long enc, long src, long dst, long rects, int count) {
		int r;
		try {
			r = (int) ANIM_COPY_MIPS.invokeExact(own, enc, src, dst, rects, count);
		} catch (Throwable t) {
			throw rethrow(t);
		}
		return r != 0;
	}

	/** AnimCopy's compute copy (mcown.m mco_anim_copy): count rects (6 ints each at rects) from src's mip into dst's mip; false if unavailable. */
	static boolean animCopy(long own, long enc, long src, long dst, int mip, long rects, int count, int maxW, int maxH) {
		int r;
		try {
			r = (int) ANIM_COPY.invokeExact(own, enc, src, dst, mip, rects, count, maxW, maxH);
		} catch (Throwable t) {
			throw rethrow(t);
		}
		return r != 0;
	}

	/**
	 * -Dmcopt.own.tl.a1Split: the next cull also writes list `list`'s draw as two draws into out (mcown.m mco_tl_a1split_req). Fails
	 * closed: false (nothing requested) when the kernel can't be made; the caller then draws the list unsplit.
	 */
	static boolean tlA1SplitReq(long own, long out, int list, int num, int den) {
		try {
			return (int) TL_A1SPLIT_REQ.invokeExact(own, out, list, num, den) == 1;
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** tl.a1Split: whether the last cull actually wrote the two draws' arguments (mcown.m mco_tl_a1split_written). */
	static boolean tlA1SplitWritten(long own) {
		try {
			return (int) TL_A1SPLIT_WRITTEN.invokeExact(own) == 1;
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** tl.a1Split: 0 when the open render pass is one mc_tl_restart supports, else the reason (mcmetal.m mc_tl_restart_ok). */
	static int tlRestartOk(long enc) {
		try {
			return (int) TL_RESTART_OK.invokeExact(enc);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** -Dmcopt.own.int.preEarly: the pre command buffer committed now (mcown.m mco_pre_commit). */
	static void preCommit(long enc) {
		try {
			PRE_COMMIT.invokeExact(enc);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void fragCull(long own, long enc, long frame, int frameLength, long fragFrame, int fragLength, long sections, long recs, long args, long lists,
		long mask, int sectionCount, int listCount) {
		fragCull(own, enc, frame, frameLength, fragFrame, fragLength, sections, recs, args, lists, mask, sectionCount, listCount, 0, 0);
	}

	/** lanes > 0: the cull lanes per section (frag_cull_s, _s16, _s8, _s4: 32, 16, 8, 4). */
	static void fragCull(long own, long enc, long frame, int frameLength, long fragFrame, int fragLength, long sections, long recs, long args, long lists,
		long mask, int sectionCount, int listCount, int lanes, int listCap) {
		try {
			FRAG_CULL.invokeExact(own, enc, frame, frameLength, fragFrame, fragLength, sections, recs, args, lists, mask, sectionCount, listCount, lanes,
				listCap);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** Solid-section occlusion for this frame (mcown.m mco_solid_occ); length 0 turns it off for the frame. */
	static void solidOcc(long own, long enc, long params, int length, long cols, int width, int height, int span) {
		try {
			SOLID_OCC.invokeExact(own, enc, params, length, cols, width, height, span);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void quadsPre(long own, long enc, long frame, int frameLength, long sections, long recs, long args, long tested, long idx, long qargs, long arena) {
		try {
			QUADS_PRE.invokeExact(own, enc, frame, frameLength, sections, recs, args, tested, idx, qargs, arena);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** top: the tiled pyramid's small top levels in one dispatch (-Dmcopt.own.hizTop). */
	static void setHizTiled(boolean on, boolean top, boolean gather) {
		try {
			HIZ_TILED.invokeExact((on ? 1 : 0) | (top ? 2 : 0) | (gather ? 4 : 0) | (Integer.getInteger("mcopt.own.frag.uoccDebug", 0) & 255) << 8
				| (Boolean.getBoolean("mcopt.own.frag.uoccEnc") ? 1 << 16 : 0)
				| ((Boolean.getBoolean("mcopt.own.frag.testFast")) ? 1 << 17 : 0)
				| (Boolean.getBoolean("mcopt.own.frag.testBox") ? 1 << 18 : 0)
				| ((Boolean.getBoolean("mcopt.own.frag.testGather")) ? 1 << 19 : 0));  // (with testFast: frag_uocc_test_fg, the pyramid read four texels a gather)  // (with testFast: frag_uocc_test_fb, the whole box's coarse reject before the sub-boxes)  // (uocc's unit test as frag_uocc_test_f: same verdicts, less work)  // (measurement: uocc's pyramid, test and finish in encoders of their own)
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static int split(long own, long enc) {
		int r;
		try {
			r = (int) SPLIT.invokeExact(own, enc);
		} catch (Throwable t) {
			throw rethrow(t);
		}
		return r;
	}

	/** The frag occlusion between its phases (mcown.m mco_frag_occ): the pass split once and the pyramid built. 1 done, 0 no pass or depth. */
	static int fragOcc(long own, long enc) {
		try {
			return (int) FRAG_OCC.invokeExact(own, enc);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** -Dmcopt.own.frag.a1Exact (mcown.m mco_frag_a1_exact): mode 0 off / 1 exact draws / 2 stats only; A1's lists; entries a list; set. */
	/** a1Exact / a2Exact's list mask (mcown.m mco_frag_exact_mask): bit id = list id has a table. */
	static void fragExactMask(long own, int lo, int hi) {
		try {
			FRAG_EXACT_MASK.invokeExact(own, lo, hi);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void fragA1Exact(long own, int mode, int lists, int listCap, int set) {
		try {
			FRAG_A1_EXACT.invokeExact(own, mode, lists, listCap, set);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** -Dmcopt.own.frag.tieClose: the tie components' record rings (OwnTerrain.tieRing), 0 none. */
	static void fragTieRing(long own, long ring) {
		try {
			FRAG_TIE_RING.invokeExact(own, ring);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** buffer zeroed (blit fill) at the start of the next frag cull's command buffer, before anything reads it. */
	static void fragClear(long own, long buffer) {
		try {
			FRAG_CLEAR.invokeExact(own, buffer);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	static void fragUoccBuffers(long own, long occVis, long tList, long bArgs, long listsB) {
		try {
			FRAG_UOCC_BUFFERS.invokeExact(own, occVis, tList, bArgs, listsB);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/**
	 * The unit occlusion between its phases (mcown.m mco_frag_uocc): the pass split once, the tiled pyramid, every tested unit's box
	 * against it, phase B's lists. clip: 16 floats. 1 split, 0 no render pass; throws with the native error otherwise.
	 */
	static int fragUocc(long own, long enc, long cullFrame, int cullLength, long fragFrame, int fragLength, long clip, long sections, long recs, long args,
		int lists, int fine) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long err = stack.nmalloc(1, 2048);
			RawMem.putByte(err, (byte) 0);
			int r;
			try {
				r = (int) FRAG_UOCC.invokeExact(own, enc, cullFrame, cullLength, fragFrame, fragLength, clip, sections, recs, args, lists, fine, err, 2048);
			} catch (Throwable t) {
				throw rethrow(t);
			}
			if (r < 0) throw new IllegalStateException(MemoryUtil.memUTF8(err));
			return r;
		}
	}

	/** The frag occlusion's per-record masks and emitted-quad counters (mcown.m mco_frag_masks). */
	static void fragMasks(long own, long masks, long stats, long statsOffset, boolean on) {
		try {
			FRAG_MASKS.invokeExact(own, masks, stats, statsOffset, on ? 1 : 0);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** 1 drawn, 0 no render encoder open; throws with the native error otherwise. */
	/** kind: 0 solid, 1 cutout, 2 flat (probe), 3 translucent; argsOffset: the draw's indirect arguments in args. */
	static int draw(long own, long enc, int kind, long frame, int frameLength, long arena, long sections, long recs, long lists, long args, long argsOffset,
		long uniforms, long atlas, long atlasSampler, long light, long lightSampler) {
		return draw(own, enc, kind, frame, frameLength, arena, sections, recs, lists, args, argsOffset, uniforms, atlas, atlasSampler, light, lightSampler, 0);
	}

	/** tfat: the cull's TUnit entries (-Dmcopt.own.quads.fatT; bound either way, read only with QuadFrame.fatT). */
	static void quadsA(long own, long enc, long frame, int frameLength, long recs, long args, long tested, long prevVis, long curVis, int visWords, long idx,
		long qargs, long tfat) {
		try {
			QUADS_A.invokeExact(own, enc, frame, frameLength, recs, args, tested, prevVis, curVis, visWords, idx, qargs, tfat);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** boxes: the per-quad bounds (-Dmcopt.own.quads.box), 0 without. */
	static int quadsB(long own, long enc, long frame, int frameLength, long sections, long recs, long args, long tested, long prevVis, long curVis, long idx,
		long qargs, long arena, long boxes, long tfat) {
		try {
			return (int) QUADS_B.invokeExact(own, enc, frame, frameLength, sections, recs, args, tested, prevVis, curVis, idx, qargs, arena, boxes, tfat);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

	/** indices != 0: the per-quad path's GPU-built index list (u32 arena vertex indices). */
	static int draw(long own, long enc, int kind, long frame, int frameLength, long arena, long sections, long recs, long lists, long args, long argsOffset,
		long uniforms, long atlas, long atlasSampler, long light, long lightSampler, long indices) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long err = stack.nmalloc(1, 2048);
			RawMem.putByte(err, (byte) 0);
			int r;
			try {
				r = (int) DRAW.invokeExact(own, enc, kind, frame, frameLength, arena, sections, recs, lists, args, argsOffset, uniforms, atlas, atlasSampler, light,
					lightSampler, indices, err, 2048);
			} catch (Throwable t) {
				throw rethrow(t);
			}
			if (r < 0) throw new IllegalStateException(MemoryUtil.memUTF8(err));
			return r;
		}
	}
	/** -Dmcopt.own.tl.a1Split: the open render encoder ended and reopened (mcmetal.m mc_tl_restart); 0 none open, 1 depth kept, 2 cleared again. */
	static int tlRestart(long enc, int mode) {
		try {
			return (int) TL_RESTART.invokeExact(enc, mode);
		} catch (Throwable t) {
			throw rethrow(t);
		}
	}

}
