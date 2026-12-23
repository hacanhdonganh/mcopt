package mcopt.metal.cpu;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import org.jspecify.annotations.Nullable;

/**
 * -Dmcopt.cpu.minimapReuse=true: Xaero's minimap is drawn again only once its picture is 4 ms old (-Dmcopt.cpu.minimapMs). It redraws the whole map, radar and frame into
 * a texture in every frame (four render passes), and shows that texture; at 600 fps most of those are never on the screen, and the
 * others differ from a picture a few ms old by nothing the eye sees.
 */
public final class MinimapReuse {
	/** Xaero's Minimap is installed, in a version that has the class MinimapReuseMixin changes. */
	public static final boolean XAERO = MinimapReuse.class.getClassLoader().getResource("xaero/hud/minimap/render/MinimapPipRenderer.class") != null;
	public static final boolean ON = XAERO && Boolean.getBoolean("mcopt.cpu.minimapReuse");
	private static final long MAX_AGE_NS = Integer.getInteger("mcopt.cpu.minimapMs", 4) * 1_000_000L;
	private static @Nullable VarHandle prepared;
	private static boolean unknown;

	private MinimapReuse() {
	}

	public static long maxAgeNs() {
		return MAX_AGE_NS;
	}

	/** Whether the picture may be reused for this state: not once Xaero marked it handled in this frame, nor in a version without that mark. */
	public static boolean fresh(Object state) {
		if (prepared == null && !unknown) {
			try {
				prepared = MethodHandles.publicLookup().findVarHandle(state.getClass(), "prepared", boolean.class);
			} catch (ReflectiveOperationException e) {
				unknown = true;
				System.err.println("mcopt: this Xaero's Minimap version draws its map in every frame (minimapReuse off): " + e);
			}
		}
		return prepared != null && !(boolean) prepared.get(state);
	}

	public static void setPrepared(Object state) {
		if (prepared != null) prepared.set(state, true);
	}
}
