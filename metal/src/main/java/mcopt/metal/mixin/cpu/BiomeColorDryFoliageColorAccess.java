package mcopt.metal.mixin.cpu;

import net.minecraft.world.level.DryFoliageColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** BiomeColorMixin: the colormap DryFoliageColor reads (replaced whenever resources reload). */
@Mixin(DryFoliageColor.class)
public interface BiomeColorDryFoliageColorAccess {
	@Accessor("pixels")
	static int[] mcopt$pixels() {
		throw new AssertionError();
	}
}
