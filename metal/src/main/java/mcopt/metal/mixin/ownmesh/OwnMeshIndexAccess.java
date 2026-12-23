package mcopt.metal.mixin.ownmesh;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MeshData.class)
public interface OwnMeshIndexAccess {
	@Accessor("indexBuffer")
	void mcopt$setIndices(ByteBufferBuilder.Result indices);
}
