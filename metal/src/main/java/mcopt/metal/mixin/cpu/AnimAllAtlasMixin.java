package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.cpu.animAll: every atlas but the blocks one is managed in its animation tick; every atlas's sprite lookups count as shown. */
@Mixin(TextureAtlas.class)
abstract class AnimAllAtlasMixin {
	@Shadow
	@Final
	private Identifier location;

	@Inject(method = "cycleAnimationFrames", at = @At("HEAD"))
	private void mcopt$allTickBegins(CallbackInfo ci) {
		AnimAll.managing = !this.location.equals(TextureAtlas.LOCATION_BLOCKS);
	}

	@Inject(method = "cycleAnimationFrames", at = @At("RETURN"))
	private void mcopt$allTickEnds(CallbackInfo ci) {
		AnimAll.managing = false;
	}

	@Inject(method = "getSprite", at = @At("RETURN"))
	private void mcopt$allShown(Identifier id, CallbackInfoReturnable<TextureAtlasSprite> cir) {
		AnimAll.shown(cir.getReturnValue());
	}
}
