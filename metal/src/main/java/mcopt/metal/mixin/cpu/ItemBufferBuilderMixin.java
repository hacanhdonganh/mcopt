package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import mcopt.metal.cpu.FastItems;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * -Dmcopt.cpu.items=true: BufferBuilder's own putBakedQuad for the BLOCK and ENTITY formats, a quad at a time (FastItems).
 * -Dmcopt.own.int.animVisible, -Dmcopt.cpu.animAll: the sprite of every quad put here (putBakedQuad) on the render thread
 * counts as shown (AnimVisible, AnimAll): items, block models on entities.
 */
@Mixin(BufferBuilder.class)
abstract class ItemBufferBuilderMixin implements VertexConsumer {
	@Shadow @Final private ByteBufferBuilder buffer;
	@Shadow private long vertexPointer;
	@Shadow private int vertices;
	@Shadow @Final private VertexFormat format;
	@Shadow @Final private PrimitiveTopology primitiveTopology;
	@Shadow @Final private boolean blockFormat;
	@Shadow @Final private boolean entityFormat;
	@Shadow @Final private int vertexSize;
	@Shadow private boolean building;
	@Shadow private int elementsToFill;

	@Shadow
	private void endLastVertex() {
	}

	@Unique
	private FastItems.Scratch mcopt$itemScratch;
	@Unique
	private static final boolean MCOPT$ANIM_VISIBLE = Boolean.getBoolean("mcopt.own.int.animVisible");
	@Unique
	private static final boolean MCOPT$ANIM_ALL = mcopt.metal.cpu.AnimAll.ON;

	@Override
	public void putBakedQuad(PoseStack.Pose pose, BakedQuad quad, QuadInstance instance) {
		if (MCOPT$ANIM_VISIBLE) mcopt.metal.own.AnimVisible.shown(quad.materialInfo().sprite());
		if (MCOPT$ANIM_ALL) mcopt.metal.cpu.AnimAll.shown(quad.materialInfo().sprite());
		// (not building: vanilla throws; lines: vanilla duplicates each vertex; within 4 of the limit: vanilla throws at the vertex past it)
		if (!FastItems.ON || !(this.blockFormat || this.entityFormat) || !FastItems.usable() || !this.building || this.primitiveTopology == PrimitiveTopology.LINES
			|| this.vertices > 16777215 - 4) {
			VertexConsumer.super.putBakedQuad(pose, quad, instance);
			return;
		}
		// four of vanilla's beginVertex, as ParticleBufferBuilderMixin: the previous vertex checked, the count, one reservation of the four
		// vertices' bytes, the pointer at the last of them (vanilla's whole-vertex addVertex leaves the missing-element mask alone)
		this.endLastVertex();
		this.vertices += 4;
		long p = this.buffer.reserve(4 * this.vertexSize);
		this.vertexPointer = p + 3L * this.vertexSize;
		FastItems.Scratch s = this.mcopt$itemScratch;
		if (s == null) this.mcopt$itemScratch = s = new FastItems.Scratch();
		FastItems.quad(p, this.entityFormat, pose, quad, instance, s);
	}

	/** 26.4's one-draw item with its own glint uv (enchanted compasses and clocks). */
	@Override
	public void putBakedQuadWithGlint(PoseStack.Pose pose, BakedQuad quad, QuadInstance instance, PoseStack.Pose decalPose) {
		if (MCOPT$ANIM_VISIBLE) mcopt.metal.own.AnimVisible.shown(quad.materialInfo().sprite());
		if (MCOPT$ANIM_ALL) mcopt.metal.cpu.AnimAll.shown(quad.materialInfo().sprite());
		if (!FastItems.ON || !FastItems.glintUsable(this.format) || !this.building || this.primitiveTopology == PrimitiveTopology.LINES
			|| this.vertices > 16777215 - 4) {
			VertexConsumer.super.putBakedQuadWithGlint(pose, quad, instance, decalPose);
			return;
		}
		this.endLastVertex();
		this.vertices += 4;
		long p = this.buffer.reserve(4 * this.vertexSize);
		this.vertexPointer = p + 3L * this.vertexSize;
		this.elementsToFill = 0;  // (this format goes element by element in vanilla, which ends with none missing)
		FastItems.Scratch s = this.mcopt$itemScratch;
		if (s == null) this.mcopt$itemScratch = s = new FastItems.Scratch();
		FastItems.glintQuad(p, pose, quad, instance, decalPose, s);
	}
}
