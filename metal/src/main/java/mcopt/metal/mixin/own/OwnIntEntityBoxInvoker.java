package mcopt.metal.mixin.own;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** OwnIntEntityCullMixin: the box vanilla's frustum test uses for an entity. */
@Mixin(EntityRenderer.class)
public interface OwnIntEntityBoxInvoker {
	@Invoker("getBoundingBoxForCulling")
	AABB mcopt$cullBox(Entity entity, float partialTicks);
}
