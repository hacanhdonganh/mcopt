package mcopt.metal.mixin.own;

import java.util.List;
import mcopt.metal.own.AnimVisible;
import net.minecraft.client.renderer.texture.SpriteLoader;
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

/** -Dmcopt.own.int.animVisible: the blocks atlas's index and animation ticks; every atlas's sprite lookups count as shown. */
@Mixin(TextureAtlas.class)
abstract class OwnAnimVisibleAtlasMixin {
	@Shadow
	@Final
	private Identifier location;
	@Shadow
	private List<TextureAtlasSprite> sprites;

	@Inject(method = "upload", at = @At("RETURN"))
	private void mcopt$index(SpriteLoader.Preparations preparations, CallbackInfo ci) {
		if (this.location.equals(TextureAtlas.LOCATION_BLOCKS)) AnimVisible.atlasUploaded(this.sprites);
	}

	@Inject(method = "cycleAnimationFrames", at = @At("HEAD"))
	private void mcopt$tickBegins(CallbackInfo ci) {
		if (this.location.equals(TextureAtlas.LOCATION_BLOCKS)) AnimVisible.tickBegins();
	}

	@Inject(method = "cycleAnimationFrames", at = @At("RETURN"))
	private void mcopt$tickEnds(CallbackInfo ci) {
		if (this.location.equals(TextureAtlas.LOCATION_BLOCKS)) AnimVisible.tickEnds();
	}

	@Inject(method = "getSprite", at = @At("RETURN"))
	private void mcopt$shown(Identifier id, CallbackInfoReturnable<TextureAtlasSprite> cir) {
		AnimVisible.shown(cir.getReturnValue());
	}
}
