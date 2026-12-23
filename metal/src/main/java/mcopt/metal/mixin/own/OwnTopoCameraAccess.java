package mcopt.metal.mixin.own;

import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** -Dmcopt.own.mesh.tTopo: the camera vanilla's compiles sort translucent quads for (OwnTopo's order at store). */
@Mixin(SectionRenderDispatcher.class)
public interface OwnTopoCameraAccess {
	@Accessor("cameraPosition")
	AtomicReference<Vec3> mcopt$cameraPosition();
}
