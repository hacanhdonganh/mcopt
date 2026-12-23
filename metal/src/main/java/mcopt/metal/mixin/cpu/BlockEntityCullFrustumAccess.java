package mcopt.metal.mixin.cpu;

import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** BlockEntityCullMixin: Frustum.isVisible's test without an AABB per block entity. */
@Mixin(Frustum.class)
public interface BlockEntityCullFrustumAccess {
	@Invoker("cubeInFrustum")
	int mcopt$cubeInFrustum(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);
}
