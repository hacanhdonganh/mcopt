package mcopt.metal.own;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import java.util.EnumMap;
import java.util.Map;
import mcopt.metal.mixin.ownmesh.OwnMeshIndexAccess;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.CrashReportUtil;
import net.minecraft.ReportedException;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

/**
 * Our own mesher (-Dmcopt.own.mesh=true, needs -Dmcopt.own.compact): vanilla's SectionCompiler.compile restated, with the solid
 * and cutout quads going into OwnQuads (compact vertices, facing buckets) instead of BufferBuilders. Vanilla's
 * ModelBlockRenderer and FluidRenderer still compute every quad, its AO, light and tint, so the picture is vanilla's.
 * Classic translucency uses BLOCK vertices with the game's index sorting. Results carries the OwnQuads (OwnQuadHolder) to the upload
 * hook; each own layer appears in renderedLayers as a 4-byte placeholder MeshData whose draw state has the layer's real
 * counts, so vanilla's task flow (section draws, upload callbacks, mesh swap) is unchanged.
 *
 * @relies net.minecraft.client.renderer.chunk.SectionCompiler.getOrBeginLayer: part of compile, restated here
 * @relies net.minecraft.client.renderer.chunk.SectionCompiler.handleBlockEntity: part of compile, restated here
 * @relies com.mojang.blaze3d.vertex.MeshData.sortQuads: the game's sort of the translucent quads, given ours
 * @relies com.mojang.blaze3d.vertex.MeshData.decodeQuadCentroids: the game's sort of the translucent quads, given ours
 */
public final class OwnMesher {
	public static final String MODE = System.getProperty("mcopt.own.mesh", "false");
	/** Our quads are what the arena gets. */
	public static final boolean ON = "true".equals(MODE) && OwnTerrain.COMPACT;
	/** -Dmcopt.own.mesh.region=true: vanilla's renderers read the neighbourhood through OwnRegion's per-compile caches. */
	static final boolean REGION = Boolean.getBoolean("mcopt.own.mesh.region");

	static {
		if ("true".equals(MODE) && !OwnTerrain.COMPACT) System.out.println("mcopt-own mesh: needs -Dmcopt.own.compact=true, off");
		if (ON && mcopt.metal.Log.ON) System.out.println("mcopt-own mesh: " + MODE);
	}

	private OwnMesher() {
	}

	/** Vanilla's compile, our outputs for solid and cutout. Null when our terrain isn't up (vanilla's compile runs then). */
	public static SectionCompiler.@Nullable Results compile(boolean ambientOcclusion, boolean cutoutLeaves, BlockStateModelSet blockModelSet,
		FluidStateModelSet fluidModelSet, BlockColors blockColors, SectionPos sectionPos, RenderSectionRegion region, VertexSorting vertexSorting,
		SectionBufferBuilderPack builders) {
		// Improved transparency uses the game's packed section data in its OIT subpasses.
		if (!OwnTerrain.takes(ChunkSectionLayer.TRANSLUCENT)) return null;
		SectionCompiler.Results results = new SectionCompiler.Results();
		OwnQuads quads = OwnQuads.get();
		Map<ChunkSectionLayer, BufferBuilder> startedLayers = new EnumMap<>(ChunkSectionLayer.class);
		mesh(ambientOcclusion, cutoutLeaves, blockModelSet, fluidModelSet, blockColors, sectionPos, region, builders, results, quads, startedLayers);
		for (Map.Entry<ChunkSectionLayer, BufferBuilder> entry : startedLayers.entrySet()) {
			ChunkSectionLayer layer = entry.getKey();
			MeshData mesh = entry.getValue().build();
			if (mesh != null) {
				// Our translucent vertices use the BLOCK layout. Minecraft's sortQuads now expects packed faces.
				var state = mesh.drawState();
				var centers = new CompactVectorArray(state.vertexCount() / 4);
				MeshData.decodeQuadCentroids(mesh.vertexBuffer(), state.vertexCount(), DefaultVertexFormat.BLOCK, centers, 0);
				results.transparencyState = new MeshData.SortState(centers, state.indexType());
				((OwnMeshIndexAccess) (Object) mesh).mcopt$setIndices(results.transparencyState.buildSortedIndexBuffer(builders.buffer(layer), vertexSorting));
				results.renderedLayers.put(layer, mesh);
			}
		}
		for (int l = 0; l < 2; l++) {
			int n = quads.layers[l].total();
			if (n == 0) continue;
			ChunkSectionLayer layer = l == 0 ? ChunkSectionLayer.SOLID : ChunkSectionLayer.CUTOUT;
			ByteBufferBuilder buffer = builders.buffer(layer);
			buffer.reserve(4);
			ByteBufferBuilder.Result placeholder = buffer.build();
			results.renderedLayers.put(layer, new MeshData(placeholder,
				new MeshData.DrawState(n * 4, n * 6, PrimitiveTopology.QUADS, IndexType.least(n * 4))));
		}
		// (-Dmcopt.own.mesh.tieGroups: the identical-corner groups, here on the worker, from the final quads)
		if (OwnTieGroups.ON) quads.groups = OwnTieGroups.build(quads, OwnTerrain.RUN);
		((OwnQuadHolder) (Object) results).mcopt$setQuads(quads);
		return results;
	}

	/** The block loop of vanilla's compile. */
	static void mesh(boolean ambientOcclusion, boolean cutoutLeaves, BlockStateModelSet blockModelSet, FluidStateModelSet fluidModelSet,
		BlockColors blockColors, SectionPos sectionPos, RenderSectionRegion region, SectionBufferBuilderPack builders, SectionCompiler.Results results,
		OwnQuads quads, Map<ChunkSectionLayer, BufferBuilder> startedLayers) {
		BlockPos minPos = sectionPos.origin();
		VisGraph visGraph = OwnVisGraph.ON ? null : new VisGraph();
		OwnVisGraph ownVis = OwnVisGraph.ON ? OwnVisGraph.get() : null;
		BlockModelLighter.enableCaching();
		ModelBlockRenderer blockRenderer = new ModelBlockRenderer(ambientOcclusion, true, blockColors);
		FluidRenderer fluidRenderer = new FluidRenderer(fluidModelSet);
		OwnRegion own = REGION ? OwnRegion.of(region, minPos) : null;
		BlockAndTintGetter level = own != null ? own : region;
		OwnBlockRenderer ownRenderer = own != null && OwnBlockRenderer.ON ? OwnBlockRenderer.get(ambientOcclusion, blockColors) : null;
		if (ownRenderer != null) ownRenderer.qrecSink = OwnQrec.ON ? quads : null;
		VertexConsumer[] translucent = new VertexConsumer[1];
		BlockQuadOutput quadOutput = (x, y, z, quad, instance) -> {
			ChunkSectionLayer layer = quad.materialInfo().layer();
			if (layer == ChunkSectionLayer.SOLID) quads.put(0, x, y, z, quad, instance);
			else if (layer == ChunkSectionLayer.CUTOUT) quads.put(1, x, y, z, quad, instance);
			else {
				if (AnimVisible.ON) quads.animSprite(quad.materialInfo().sprite());
				writeQuad(translucent(startedLayers, builders, translucent), x, y, z, quad, instance, quad.materialInfo().lightEmission());
			}
		};
		BlockQuadOutput opaqueQuadOutput = (x, y, z, quad, instance) -> quads.put(0, x, y, z, quad, instance);
		if (ownRenderer != null) ownRenderer.solidOutput = opaqueQuadOutput;
		OwnLeaves.begin(cutoutLeaves, minPos);
		QuadInstance fluid = new QuadInstance();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		var smooth = ambientOcclusion && Boolean.getBoolean("mcopt.cpu.fluidSmooth") ? new mcopt.metal.cpu.FluidSmooth() : null;
		FluidRenderer.Output fluidOutput = (layer, x, y, z, quad, color, brightness, light) -> {
			fluid.setColor(color);
			fluid.setBrightness((short) brightness);
			fluid.setLightCoords(light);
			if (smooth != null) smooth.light(level, pos, x, y, z, quad, light, fluid);
			VertexConsumer sink = layer == ChunkSectionLayer.SOLID ? quads.fluid[0] : layer == ChunkSectionLayer.CUTOUT ? quads.fluid[1]
				: translucent(startedLayers, builders, translucent);
			writeQuad(sink, x, y, z, quad, fluid, 0);
		};
		// With Fabric API's renderer API loaded, blocks go through its renderer as Fabric API's own compile patch does
		OwnApi.Mesher api = OwnApi.mesher(ambientOcclusion, blockColors, quads, () -> translucent(startedLayers, builders, translucent));
		// BlockPos.betweenClosed's order (x fastest, then y, then z) with its one mutable cursor, without the iterator
		int minX = minPos.getX(), minY = minPos.getY(), minZ = minPos.getZ();
		for (int i = 0; i < 4096; i++) {
			pos.set(minX + (i & 15), minY + (i >> 4 & 15), minZ + (i >> 8));
			BlockState blockState = level.getBlockState(pos);
			if (!blockState.isAir()) {
				try {
					if (blockState.isSolidRender()) {
						if (ownVis != null) ownVis.setOpaque(i & 15, i >> 4 & 15, i >> 8);
						else visGraph.setOpaque(pos);
					}
					if (blockState.hasBlockEntity()) {
						BlockEntity blockEntity = region.getBlockEntity(pos);
						if (blockEntity != null) results.blockEntities.add(blockEntity);
					}
					FluidState fluidState = blockState.getFluidState();
					if (!fluidState.isEmpty()) {
						if (AnimVisible.ON) quads.animFluid(fluidModelSet.get(fluidState));
						fluidRenderer.tesselate(level, pos, fluidOutput, blockState, fluidState);
					}
					if (blockState.getRenderShape() == RenderShape.MODEL && api != null) {
						// vanilla's region, not OwnRegion: Fabric API extends RenderSectionRegion (block entity render data, biomes) for FRAPI models
						api.block(SectionPos.sectionRelative(pos.getX()), SectionPos.sectionRelative(pos.getY()), SectionPos.sectionRelative(pos.getZ()), region, pos,
							blockState, blockModelSet.get(blockState), blockState.getSeed(pos));
					} else if (blockState.getRenderShape() == RenderShape.MODEL && ownRenderer != null) {
						ownRenderer.tesselateBlock(ModelBlockRenderer.forceOpaque(cutoutLeaves, blockState) ? opaqueQuadOutput : quadOutput,
							SectionPos.sectionRelative(pos.getX()), SectionPos.sectionRelative(pos.getY()), SectionPos.sectionRelative(pos.getZ()), own, pos,
							blockState, blockModelSet.get(blockState), blockState.getSeed(pos));
					} else if (blockState.getRenderShape() == RenderShape.MODEL) {
						blockRenderer.tesselateBlock(ModelBlockRenderer.forceOpaque(cutoutLeaves, blockState) ? opaqueQuadOutput : quadOutput,
							SectionPos.sectionRelative(pos.getX()), SectionPos.sectionRelative(pos.getY()), SectionPos.sectionRelative(pos.getZ()), level, pos,
							blockState, blockModelSet.get(blockState), blockState.getSeed(pos));
					}
				} catch (Throwable t) {
					CrashReport report = CrashReport.forThrowable(t, "Tesselating block in world");
					CrashReportCategory category = report.addCategory("Block being tesselated");
					CrashReportUtil.populateBlockDetails(category, region, pos, blockState);
					throw new ReportedException(report);
				}
			}
		}
		BlockModelLighter.clearCache();
		if (own != null) own.release();
		results.visibilitySet = ownVis != null ? ownVis.resolve() : visGraph.resolve();
	}

	private static void writeQuad(VertexConsumer out, float x, float y, float z, BakedQuad quad, QuadInstance instance, int emission) {
		for (int v = 0; v < 4; v++) {
			var p = quad.position(v);
			long uv = quad.packedUV(v);
			out.addVertex(x + p.x(), y + p.y(), z + p.z(), ARGB.scaleRGB(instance.getColor(), instance.getBrightness(v)),
				UVPair.unpackU(uv), UVPair.unpackV(uv), 0, instance.getLightCoordsWithEmission(v, emission), 0, 0, 0);
		}
	}

	private static VertexConsumer translucent(Map<ChunkSectionLayer, BufferBuilder> startedLayers, SectionBufferBuilderPack builders, VertexConsumer[] cache) {
		VertexConsumer c = cache[0];
		if (c == null) {
			BufferBuilder builder = new BufferBuilder(builders.buffer(ChunkSectionLayer.TRANSLUCENT), PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
			startedLayers.put(ChunkSectionLayer.TRANSLUCENT, builder);
			cache[0] = c = builder;
		}
		return c;
	}

}
