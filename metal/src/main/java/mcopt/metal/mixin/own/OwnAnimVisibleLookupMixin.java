package mcopt.metal.mixin.own;

import mcopt.metal.own.AnimVisible;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.model.sprite.SpriteId;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.own.int.animVisible: a sprite looked up through the atlas manager (entity fire, block entities' materials) counts as shown. */
@Mixin(AtlasManager.class)
abstract class OwnAnimVisibleLookupMixin {
	@Inject(method = "get", at = @At("RETURN"))
	private void mcopt$shown(SpriteId sprite, CallbackInfoReturnable<TextureAtlasSprite> cir) {
		AnimVisible.shown(cir.getReturnValue());
	}
}
