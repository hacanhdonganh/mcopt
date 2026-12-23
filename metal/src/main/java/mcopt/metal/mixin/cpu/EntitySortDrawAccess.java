package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** EntitySortMixin: how a staged draw's quads are sorted. */
@Mixin(StagedVertexBuffer.Draw.class)
public interface EntitySortDrawAccess {
	@Accessor("quadSorting")
	VertexSorting mcopt$quadSorting();
}
