package mcopt.metal.mixin.cpu;

import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** FogOcclusion: whether fog is drawn at all (FogRenderer.toggleFog). */
@Mixin(FogRenderer.class)
public interface FogOcclusionFogAccess {
	@Accessor("fogEnabled")
	static boolean mcopt$fogEnabled() {
		throw new AssertionError();
	}
}
