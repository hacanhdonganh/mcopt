package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.model.sprite.SpriteId;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.cpu.animAll: a sprite looked up through the atlas manager (block entities' and entities' materials) counts as shown. */
@Mixin(AtlasManager.class)
abstract class AnimAllLookupMixin {
	@Inject(method = "get", at = @At("RETURN"))
	private void mcopt$allShown(SpriteId sprite, CallbackInfoReturnable<TextureAtlasSprite> cir) {
		AnimAll.shown(cir.getReturnValue());
	}
}
