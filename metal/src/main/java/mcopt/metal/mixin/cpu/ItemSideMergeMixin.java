package mcopt.metal.mixin.cpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.cuboid.ItemModelGenerator;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.itemSides=true: Sodium's generated item models. 26.3 gives a flat item's sprite one side quad per edge pixel
 * (ItemModelGenerator.bakeSideFaces): a 16x16 sword has dozens, drawn for every held, dropped, framed and GUI item every frame. Here the
 * quads vanilla bakes are collected and runs of them merged: quads facing the same way on the same plane, of the same material and
 * depth, each starting where the last ended, become one quad whose two leading corners are the first quad's and two trailing corners the
 * last quad's (positions and UVs as vanilla baked them, so the texels keep their order and orientation). Only for the plain layout
 * (depth along z, facing up, down, west or east: no model rotation); anything else is added as baked. Inside a merged run the UVs
 * run straight through instead of each pixel's being shrunk by 0.1 at its own ends, which can move a texel boundary by a fraction of
 * a texel: switchable.
 */
@Mixin(ItemModelGenerator.class)
abstract class ItemSideMergeMixin {
	@Unique
	private static final ThreadLocal<List<BakedQuad>> MCOPT$SIDES = new ThreadLocal<>();

	@Inject(method = "bakeSideFaces", at = @At("HEAD"))
	private static void mcopt$collect(QuadCollection.Builder builder, ModelBaker.Interner interner, ModelState modelState, BakedQuad.MaterialInfo material, int layer,
		CallbackInfo ci) {
		MCOPT$SIDES.set(new ArrayList<>());
	}

	@Redirect(method = "bakeSideFaces", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/resources/model/geometry/QuadCollection$Builder;addUnculledFace(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)Lnet/minecraft/client/resources/model/geometry/QuadCollection$Builder;"))
	private static QuadCollection.Builder mcopt$hold(QuadCollection.Builder builder, BakedQuad quad) {
		List<BakedQuad> sides = MCOPT$SIDES.get();
		if (sides == null) return builder.addUnculledFace(quad);
		sides.add(quad);
		return builder;
	}

	@Inject(method = "bakeSideFaces", at = @At("RETURN"))
	private static void mcopt$merge(QuadCollection.Builder builder, ModelBaker.Interner interner, ModelState modelState, BakedQuad.MaterialInfo material, int layer,
		CallbackInfo ci) {
		List<BakedQuad> sides = MCOPT$SIDES.get();
		MCOPT$SIDES.remove();
		if (sides == null) return;
		for (BakedQuad q : merged(sides)) builder.addUnculledFace(q);
	}

	/** The run axis of a side quad (0 x, 1 y) or -1 if it isn't in the plain layout. */
	@Unique
	private static int runAxis(BakedQuad q) {
		Direction d = q.direction();
		int axis = d == Direction.UP || d == Direction.DOWN ? 0 : d == Direction.WEST || d == Direction.EAST ? 1 : -1;
		if (axis < 0) return -1;
		float plane = coord(q.position(0), axis == 0 ? 1 : 0);
		float z0 = q.position(0).z(), z1 = z0;
		for (int i = 0; i < 4; i++) {
			Vector3fc p = q.position(i);
			if (coord(p, axis == 0 ? 1 : 0) != plane) return -1;
			if (p.z() != z0) {
				if (z1 != z0 && p.z() != z1) return -1;
				z1 = p.z();
			}
		}
		return z1 == z0 ? -1 : axis;
	}

	@Unique
	private static float coord(Vector3fc p, int axis) {
		return axis == 0 ? p.x() : axis == 1 ? p.y() : p.z();
	}

	@Unique
	private static float min(BakedQuad q, int axis) {
		float m = Float.POSITIVE_INFINITY;
		for (int i = 0; i < 4; i++) m = Math.min(m, coord(q.position(i), axis));
		return m;
	}

	@Unique
	private static float max(BakedQuad q, int axis) {
		float m = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < 4; i++) m = Math.max(m, coord(q.position(i), axis));
		return m;
	}

	@Unique
	private static List<BakedQuad> merged(List<BakedQuad> sides) {
		List<BakedQuad> out = new ArrayList<>(sides.size());
		// groups: same facing, plane, material and depth pair, in first-seen order
		Map<List<Object>, List<BakedQuad>> groups = new LinkedHashMap<>();
		for (BakedQuad q : sides) {
			int axis = runAxis(q);
			if (axis < 0) {
				out.add(q);
				continue;
			}
			float zMin = min(q, 2), zMax = max(q, 2);
			List<Object> key = List.of(q.direction(), coord(q.position(0), axis == 0 ? 1 : 0), q.materialInfo(), zMin, zMax);
			groups.computeIfAbsent(key, k -> new ArrayList<>()).add(q);
		}
		for (List<BakedQuad> group : groups.values()) {
			int axis = runAxis(group.get(0));
			group.sort(Comparator.comparingDouble(q -> min(q, axis)));
			int runStart = 0;
			for (int i = 1; i <= group.size(); i++) {
				if (i < group.size() && min(group.get(i), axis) == max(group.get(i - 1), axis)) continue;
				// the run [runStart, i): one quad if it joins cleanly, else every quad as vanilla baked it
				BakedQuad joined = i - runStart == 1 ? group.get(runStart) : join(group.get(runStart), group.get(i - 1), axis);
				if (joined != null) out.add(joined);
				else out.addAll(group.subList(runStart, i));
				runStart = i;
			}
		}
		return out;
	}

	/** first's corners at its run start, last's at its run end, in first's corner order; null if they don't make one rectangle. */
	@Unique
	private static BakedQuad join(BakedQuad first, BakedQuad last, int axis) {
		float start = min(first, axis), end = max(last, axis), endOfFirst = max(first, axis);
		Vector3fc[] p = new Vector3fc[4];
		long[] uv = new long[4];
		for (int i = 0; i < 4; i++) {
			Vector3fc v = first.position(i);
			if (coord(v, axis) == start) {
				p[i] = v;
				uv[i] = first.packedUV(i);
				continue;
			}
			if (coord(v, axis) != endOfFirst) return null;
			int match = -1;
			for (int j = 0; j < 4 && match < 0; j++) {
				Vector3fc w = last.position(j);
				if (coord(w, axis) == end && w.z() == v.z()) match = j;
			}
			if (match < 0) return null;
			p[i] = last.position(match);
			uv[i] = last.packedUV(match);
		}
		return new BakedQuad(p[0], p[1], p[2], p[3], uv[0], uv[1], uv[2], uv[3], first.direction(), first.materialInfo());
	}
}
