package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.animAll: a GUI sprite drawn as a sprite (not looked up by name, which getSprite already counts) counts as shown; the
 * four-int overload goes through this one.
 */
@Mixin(GuiGraphicsExtractor.class)
abstract class AnimAllGuiMixin {
	@Inject(method = "blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V", at = @At("HEAD"))
	private void mcopt$allShown(GuiPipeline pipeline, TextureAtlasSprite sprite, int x, int y, int width, int height, int color, CallbackInfo ci) {
		AnimAll.shown(sprite);
	}
}
