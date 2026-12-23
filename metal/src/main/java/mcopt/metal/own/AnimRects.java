package mcopt.metal.own;

import org.lwjgl.system.MemoryUtil;

/**
 * The animation copies' rectangle lists (AnimCopy, AnimOnePass), in one heap buffer that grows and is kept: on LWJGL's 64 KB
 * thread stack a resource pack's atlas with thousands of animated sprites threw OutOfMemoryError on the render thread. Render
 * thread only; the native copies read the rectangles while encoding, so the next tick can reuse the buffer.
 */
final class AnimRects {
	private static long address;
	private static long capacity;

	private AnimRects() {
	}

	static long get(long bytes) {
		if (bytes > capacity) {
			long cap = Math.max(bytes, capacity * 2);
			address = address == 0 ? MemoryUtil.nmemAllocChecked(cap) : MemoryUtil.nmemReallocChecked(address, cap);
			capacity = cap;
		}
		return address;
	}
}
