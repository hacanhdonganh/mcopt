package mcopt.metal.cpu;

import mcopt.metal.own.OwnTerrain;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.material.FogType;

/**
 * -Dmcopt.cpu.fogOcclusion=true: Sodium's fog occlusion. A section whose whole box lies past the fog end is left out of vanilla's
 * visible-section list (SectionOcclusionGraph.addSectionsInFrustum), so its terrain, block entities and translucent geometry aren't
 * drawn, and it isn't rebuilt while hidden. 26.3 has no fog test of its own; this matters in water, lava, powder snow and under
 * Blindness or Darkness, where most of the world is fog.
 *
 * <p>Same picture: only in frames without a sky pass (lava, powder snow, Blindness / Darkness, and water with mcopt.cpu.skyFluid,
 * which leaves the sky out there), so what shows where a section was is the main target's clear colour, vanilla's fog colour. A
 * fragment past the environmental end gets the fog colour whole when its alpha is 1 (apply_fog mixes by fogValue * FogColor.a), and
 * a vertex's distance interpolates between values past the end, so every fragment of a section wholly past it is the fog colour. The
 * end is taken as the largest of the environmental start and end and the clouds' end (clouds behind a hidden section are fogged
 * whole too), plus MARGIN for block models that reach outside their section.
 *
 * <p>The list is rebuilt only when the frustum or camera moves (LevelExtractor.extract), but fog changes on its own (the water fog
 * opens up over several seconds after diving in): a change of the limit by more than a block asks for a rebuild.
 *
 * <p>With -Dmcopt.own.sphereFog (OwnTerrain.SPHERE_FOG) the render-distance fog is a sphere too, sky or not: a section past its end is
 * left out here, plus the distance the camera can move before vanilla rebuilds the list (the cull has the exact test each frame). Not with
 * improved transparency: vanilla draws the water then, with its cylindrical fog.
 */
public final class FogOcclusion {
	/** Blocks of model geometry a section can have outside its 16-block box. */
	private static final double MARGIN = 2.0;
	/** Vanilla rebuilds the visible list when the camera crosses an 8-block cell: at most its diagonal behind. */
	private static final float LIST_SLACK = 14.0F;
	private static final boolean MEDIUM = Boolean.getBoolean("mcopt.cpu.fogOcclusion");
	/** The limit the visible list was last built with; -1 none (nothing hidden). */
	private static float applied = -1;
	private static double camX, camY, camZ, limitSq;

	private FogOcclusion() {
	}

	/** This frame's limit (blocks from the camera) past which a section is hidden, or -1 when nothing may be. */
	public static float limit(CameraRenderState camera, boolean fogEnabled) {
		FogData fog = camera.fogData;
		if (!fogEnabled || fog == null || fog.color == null || fog.color.w < 1.0F || camera.pos == null) return -1;
		float medium = MEDIUM ? medium(camera, fog) : -1;
		if (!OwnTerrain.SPHERE_FOG || !OwnTerrain.takes(ChunkSectionLayer.TRANSLUCENT)) return medium;
		float sphere = fog.renderDistanceEnd + LIST_SLACK;
		return !(sphere > LIST_SLACK) || !Float.isFinite(sphere) ? medium : medium < 0 ? sphere : Math.min(medium, sphere);
	}

	/** The limit in water, lava, powder snow and under Blindness or Darkness. */
	private static float medium(CameraRenderState camera, FogData fog) {
		boolean noSky = camera.fogType == FogType.LAVA || camera.fogType == FogType.POWDER_SNOW
			|| camera.entityRenderState != null && camera.entityRenderState.doesMobEffectBlockSky;
		if (!noSky) return -1;
		float end = Math.max(Math.max(fog.environmentalStart, fog.environmentalEnd), fog.cloudEnd);
		return end > 0 && Float.isFinite(end) ? end : -1;
	}

	/** Whether the visible list should be rebuilt for limit (it was built with another one). */
	public static boolean stale(float limit) {
		if ((limit < 0) != (applied < 0)) return true;
		return limit >= 0 && Math.abs(limit - applied) > 1.0F;
	}

	/** Render thread, before the visible list is rebuilt: the limit and camera it is built with. */
	public static void begin(CameraRenderState camera, float limit) {
		applied = limit;
		if (limit < 0) return;
		camX = camera.pos.x;
		camY = camera.pos.y;
		camZ = camera.pos.z;
		double l = limit + MARGIN;
		limitSq = l * l;
	}

	/** Whether section lies wholly past the limit set by begin. */
	public static boolean hidden(SectionRenderDispatcher.RenderSection section) {
		if (applied < 0) return false;
		var o = section.getRenderOrigin();
		double dx = axis(camX, o.getX()), dy = axis(camY, o.getY()), dz = axis(camZ, o.getZ());
		return dx * dx + dy * dy + dz * dz > limitSq;
	}

	/** The camera's distance along one axis to [lo, lo + 16]. */
	private static double axis(double cam, int lo) {
		return cam < lo ? lo - cam : cam > lo + 16 ? cam - (lo + 16) : 0;
	}
}
