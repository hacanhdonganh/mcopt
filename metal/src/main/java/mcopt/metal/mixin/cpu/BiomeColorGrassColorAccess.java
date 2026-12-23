package mcopt.metal.mixin.cpu;

import net.minecraft.world.level.GrassColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** BiomeColorMixin: the colormap GrassColor reads (replaced whenever resources reload). */
@Mixin(GrassColor.class)
public interface BiomeColorGrassColorAccess {
	@Accessor("pixels")
	static int[] mcopt$pixels() {
		throw new AssertionError();
	}
}
