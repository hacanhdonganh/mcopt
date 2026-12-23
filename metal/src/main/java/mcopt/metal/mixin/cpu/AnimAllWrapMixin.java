package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.UvMapping;
import org.spongepowered.asm.mixin.Mixin;

/** -Dmcopt.cpu.animAll: a sprite wrapping a consumer (a model drawn with a material, ModelFeatureRenderer) counts as shown. */
@Mixin(TextureAtlasSprite.class)
abstract class AnimAllWrapMixin implements UvMapping {
	@Override
	public VertexConsumer wrap(VertexConsumer delegate) {
		AnimAll.shown((TextureAtlasSprite) (Object) this);
		return UvMapping.super.wrap(delegate);
	}
}
