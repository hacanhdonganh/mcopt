package mcopt.metal.mixin.cpu;

import java.util.Optional;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.biomeColor=true: Sodium's biome colours. A biome's base grass colour, foliage colour and dry foliage colour depend only on
 * its climate and overrides (fixed) and on the colormap loaded (GrassColor / FoliageColor / DryFoliageColor.pixels, a new array on
 * every resource reload); 26.3 works each out on every call (an Optional, for foliage a Supplier, the clamps and the colormap lookup),
 * and the section compiler calls them for every tinted block and every position of its biome blend. Here each is kept per biome with the
 * colormap array it came from, and worked out again (vanilla's way) when that array changes. Same colours.
 *
 * @relies net.minecraft.world.level.GrassColor.pixels written only from GrassColor.<clinit>, GrassColor.init: a new colormap is a new array
 * @relies net.minecraft.world.level.FoliageColor.pixels written only from FoliageColor.<clinit>, FoliageColor.init: the same
 * @relies net.minecraft.world.level.DryFoliageColor.pixels written only from DryFoliageColor.<clinit>, DryFoliageColor.init: the same
 * @relies Biome.climateSettings written only from Biome.<init>: fixed for a biome's life
 * @relies Biome.specialEffects written only from Biome.<init>: fixed for a biome's life
 */
@Mixin(Biome.class)
abstract class BiomeColorMixin {
	@Shadow @Final private BiomeSpecialEffects specialEffects;

	@Unique
	private static final class Cached {
		final int[] pixels;
		final int color;

		Cached(int[] pixels, int color) {
			this.pixels = pixels;
			this.color = color;
		}
	}

	@Unique private Cached mcopt$grass, mcopt$foliage, mcopt$dryFoliage;

	@Shadow
	private int getGrassColorFromTexture() {
		return 0;
	}

	@Shadow
	private int getFoliageColorFromTexture() {
		return 0;
	}

	@Shadow
	private int getDryFoliageColorFromTexture() {
		return 0;
	}

	@Inject(method = "getBaseGrassColor", at = @At("HEAD"), cancellable = true)
	private void mcopt$grass(CallbackInfoReturnable<Integer> cir) {
		int[] px = BiomeColorGrassColorAccess.mcopt$pixels();
		Cached c = this.mcopt$grass;
		if (c == null || c.pixels != px) {
			Optional<Integer> o = this.specialEffects.grassColorOverride();
			this.mcopt$grass = c = new Cached(px, o.isPresent() ? o.get() : this.getGrassColorFromTexture());
		}
		cir.setReturnValue(c.color);
	}

	@Inject(method = "getFoliageColor", at = @At("HEAD"), cancellable = true)
	private void mcopt$foliage(CallbackInfoReturnable<Integer> cir) {
		int[] px = BiomeColorFoliageColorAccess.mcopt$pixels();
		Cached c = this.mcopt$foliage;
		if (c == null || c.pixels != px) {
			Optional<Integer> o = this.specialEffects.foliageColorOverride();
			this.mcopt$foliage = c = new Cached(px, o.isPresent() ? o.get() : this.getFoliageColorFromTexture());
		}
		cir.setReturnValue(c.color);
	}

	@Inject(method = "getDryFoliageColor", at = @At("HEAD"), cancellable = true)
	private void mcopt$dryFoliage(CallbackInfoReturnable<Integer> cir) {
		int[] px = BiomeColorDryFoliageColorAccess.mcopt$pixels();
		Cached c = this.mcopt$dryFoliage;
		if (c == null || c.pixels != px) {
			Optional<Integer> o = this.specialEffects.dryFoliageColorOverride();
			this.mcopt$dryFoliage = c = new Cached(px, o.isPresent() ? o.get() : this.getDryFoliageColorFromTexture());
		}
		cir.setReturnValue(c.color);
	}
}
