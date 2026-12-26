package mcopt.metal.cpu;

import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;

/**
 * -Dmcopt.cpu.sectionRing: the camera's step into another section moves only the slots that change. Vanilla's
 * RotatingSectionStorage.repositionCenter asks every slot of the grid ((2r + 1)^2 columns, each the world's height) whether its section
 * is still the right one, on the render thread, twice (the ViewArea's grid and SectionUpdateTracker's). A slot keeps its section as long as
 * the section's column stays in range, so after a step only the columns that came into range have slots to set.
 *
 * Exact: the same calls of setSectionNode in the same order (grid x, grid z, height). It rests on repositionCenter being the only caller
 * of setSectionNode after a value is made, so that before the step every slot holds the section the old centre gives it.
 *
 * @relies RotatingSectionStorage$Value.setSectionNode only from RotatingSectionStorage.repositionCenter,
 *     SectionRenderDispatcher$RenderSection.<init>: before a step every slot holds the section the old centre gives it
 * @relies RotatingSectionStorage.centerSectionPos written only from RotatingSectionStorage.<init>, RotatingSectionStorage.repositionCenter:
 *     the old centre is the one the slots were set for
 */
public final class SectionRing {
	private SectionRing() {
	}

	/** Whether a step from one centre to the other leaves columns in range (else, as from the first centre, vanilla's own loop is as good). */
	public static boolean overlaps(SectionPos from, SectionPos to, int size) {
		return Math.abs((long) to.x() - from.x()) < size && Math.abs((long) to.z() - from.z()) < size;
	}

	/** The slots of the columns new in range, set. The storage's centre is already `to`; size: columns a side (2 * radius + 1). */
	public static void step(RotatingSectionStorage<?> storage, SectionPos from, SectionPos to, int radius, int size, int minY, int height) {
		int minX = to.x() - radius, minZ = to.z() - radius;
		int dz = to.z() - from.z(), count = Math.abs(dz);
		int first = dz > 0 ? minZ + size - dz : minZ;  // the new columns' lowest z
		int ahead = Math.floorMod(-first, size);  // how many of them come before grid z 0, so after the others in the grid's order
		for (int gx = 0; gx < size; gx++) {
			int x = minX + Math.floorMod(gx - minX, size);
			if (Math.abs(x - from.x()) > radius) {
				for (int gz = 0; gz < size; gz++) column(storage, x, minZ + Math.floorMod(gz - minZ, size), minY, height);
			} else {
				for (int i = ahead; i < count; i++) column(storage, x, first + i, minY, height);
				for (int i = 0; i < Math.min(ahead, count); i++) column(storage, x, first + i, minY, height);
			}
		}
	}

	private static void column(RotatingSectionStorage<?> storage, int x, int z, int minY, int height) {
		for (int y = minY; y < minY + height; y++) {
			RotatingSectionStorage.Value value = storage.getValue(x, y, z);
			long node = SectionPos.asLong(x, y, z);
			if (value.getSectionNode() != node) value.setSectionNode(node);
		}
	}
}
