package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** StagedDirectMixin: a staged draw's data. */
@Mixin(StagedVertexBuffer.Draw.class)
public interface StagedDirectDrawAccess {
	@Accessor("vertexBufferSlices")
	List<ByteBufferBuilder.Result> mcopt$slices();

	@Accessor("vertexOffset")
	int mcopt$vertexOffset();

	@Accessor("indexOffset")
	int mcopt$indexOffset();

	@Accessor("quadSorting")
	VertexSorting mcopt$sorting();

	@Invoker("indexType")
	IndexType mcopt$indexType();

	@Invoker("freeVertexData")
	void mcopt$freeVertexData();
}
