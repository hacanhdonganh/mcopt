package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import mcopt.metal.cpu.FastCube;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** -Dmcopt.cpu.cube=true: an ENTITY BufferBuilder takes a model box's vertices at once (FastCube). */
@Mixin(BufferBuilder.class)
abstract class ModelCubeBufferBuilderMixin implements FastCube.Sink {
	@Shadow @Final private ByteBufferBuilder buffer;
	@Shadow private long vertexPointer;
	@Shadow private int vertices;
	@Shadow @Final private PrimitiveTopology primitiveTopology;
	@Shadow @Final private boolean entityFormat;
	@Shadow private boolean building;

	@Shadow
	private void endLastVertex() {
	}

	@Unique
	private FastCube.Scratch mcopt$cubeScratch;

	@Override
	public boolean mcopt$cube(FastCube.Shape shape, PoseStack.Pose pose, int lightCoords, int overlayCoords, int color) {
		int n = shape.vertices;
		// (not building: vanilla throws; lines: vanilla duplicates each vertex; close to the limit: vanilla throws at the vertex past it)
		if (!this.entityFormat || !FastCube.usable() || !this.building || this.primitiveTopology == PrimitiveTopology.LINES
			|| this.vertices > 16777215 - n) return false;
		// n of vanilla's beginVertex (as ItemBufferBuilderMixin)
		this.endLastVertex();
		this.vertices += n;
		long p = this.buffer.reserve(n * 36);
		this.vertexPointer = p + (n - 1) * 36L;
		FastCube.Scratch s = this.mcopt$cubeScratch;
		if (s == null) this.mcopt$cubeScratch = s = new FastCube.Scratch();
		FastCube.write(p, shape, pose, lightCoords, overlayCoords, color, s);
		return true;
	}
}
