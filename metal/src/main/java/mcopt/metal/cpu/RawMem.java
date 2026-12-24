package mcopt.metal.cpu;

import java.lang.reflect.Field;
import org.lwjgl.system.MemoryUtil;
import sun.misc.Unsafe;

/**
 * -Dmcopt.cpu.intrinsics=true: Sodium's memory intrinsics. LWJGL 3.4.3's MemoryUtil.memPut* / memGet* go through its MemoryBackend
 * interface (on JDK 25+ in this game, MemoryBackendUnsafeLegacy: sun.misc.Unsafe underneath); these call sun.misc.Unsafe directly. Fully
 * compiled code is the same (measured 1.35 ns a BLOCK vertex both ways); the interpreter and C1, which run every path before C2 has it
 * and every path C2 never compiles, skip an interface call per access. Same stores and loads, native order, as MemoryUtil's.
 *
 * <p>Used by BufferBuilder (IntrinsicsBufferBuilderMixin) and mcopt's own writers. Off, or when Unsafe can't be reached or doesn't write
 * (a JDK that denies its memory access): MemoryUtil's, as before.
 */
@SuppressWarnings("removal") // (sun.misc.Unsafe's memory access: find() falls back to MemoryUtil where a JDK denies it)
public final class RawMem {
	private static final Unsafe UNSAFE = Boolean.getBoolean("mcopt.cpu.intrinsics") ? find() : null;
	/** Whether accesses go straight to Unsafe. */
	public static final boolean ON = UNSAFE != null;

	private RawMem() {
	}

	/** sun.misc.Unsafe, if it can be had and a store through it reads back through MemoryUtil. */
	private static Unsafe find() {
		try {
			Field f = Unsafe.class.getDeclaredField("theUnsafe");
			f.setAccessible(true);
			Unsafe u = (Unsafe) f.get(null);
			long p = MemoryUtil.nmemAlloc(8);
			try {
				u.putLong(p, 0x0102030405060708L);
				if (MemoryUtil.memGetLong(p) != 0x0102030405060708L || u.getInt(p) != MemoryUtil.memGetInt(p)) return null;
			} finally {
				MemoryUtil.nmemFree(p);
			}
			if (mcopt.metal.Log.ON) System.out.println("mcopt-cpu intrinsics: on");
			return u;
		} catch (Throwable t) {
			System.out.println("mcopt-cpu intrinsics: off (" + t + ")");
			return null;
		}
	}

	public static void putByte(long p, byte v) {
		if (ON) UNSAFE.putByte(p, v);
		else MemoryUtil.memPutByte(p, v);
	}

	public static void putShort(long p, short v) {
		if (ON) UNSAFE.putShort(p, v);
		else MemoryUtil.memPutShort(p, v);
	}

	public static void putInt(long p, int v) {
		if (ON) UNSAFE.putInt(p, v);
		else MemoryUtil.memPutInt(p, v);
	}

	public static void putLong(long p, long v) {
		if (ON) UNSAFE.putLong(p, v);
		else MemoryUtil.memPutLong(p, v);
	}

	public static void putFloat(long p, float v) {
		if (ON) UNSAFE.putFloat(p, v);
		else MemoryUtil.memPutFloat(p, v);
	}

	public static void putDouble(long p, double v) {
		if (ON) UNSAFE.putDouble(p, v);
		else MemoryUtil.memPutDouble(p, v);
	}

	public static byte getByte(long p) {
		return ON ? UNSAFE.getByte(p) : MemoryUtil.memGetByte(p);
	}

	public static short getShort(long p) {
		return ON ? UNSAFE.getShort(p) : MemoryUtil.memGetShort(p);
	}

	public static int getInt(long p) {
		return ON ? UNSAFE.getInt(p) : MemoryUtil.memGetInt(p);
	}

	public static long getLong(long p) {
		return ON ? UNSAFE.getLong(p) : MemoryUtil.memGetLong(p);
	}

	public static float getFloat(long p) {
		return ON ? UNSAFE.getFloat(p) : MemoryUtil.memGetFloat(p);
	}

	public static double getDouble(long p) {
		return ON ? UNSAFE.getDouble(p) : MemoryUtil.memGetDouble(p);
	}
}
