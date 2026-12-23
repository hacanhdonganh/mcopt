package mcopt.metal.mixin.cpu;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** FogOcclusion: the flag that makes the next extract rebuild the visible list. */
@Mixin(SectionOcclusionGraph.class)
public interface FogOcclusionGraphAccess {
	@Accessor("needsFrustumUpdate")
	AtomicBoolean mcopt$needsFrustumUpdate();
}
