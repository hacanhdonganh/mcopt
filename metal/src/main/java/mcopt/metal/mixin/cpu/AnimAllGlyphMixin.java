package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.animAll: a sprite drawn as a glyph in text (an atlas sprite text object) counts as shown. */
@Mixin(targets = "net.minecraft.client.gui.font.AtlasGlyphProvider$Instance")
abstract class AnimAllGlyphMixin {
	@Shadow
	@Final
	private TextureAtlasSprite sprite;

	@Inject(method = "renderSprite", at = @At("HEAD"))
	private void mcopt$allShown(Matrix4fc pose, VertexConsumer buffer, int packedLightCoords, float offsetX, float offsetY, float z, int outlineColor,
		CallbackInfo ci) {
		AnimAll.shown(this.sprite);
	}
}
