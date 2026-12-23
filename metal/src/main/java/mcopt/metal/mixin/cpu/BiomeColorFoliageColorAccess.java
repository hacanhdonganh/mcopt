package mcopt.metal.mixin.cpu;

import net.minecraft.world.level.FoliageColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** BiomeColorMixin: the colormap FoliageColor reads (replaced whenever resources reload). */
@Mixin(FoliageColor.class)
public interface BiomeColorFoliageColorAccess {
	@Accessor("pixels")
	static int[] mcopt$pixels() {
		throw new AssertionError();
	}
}
