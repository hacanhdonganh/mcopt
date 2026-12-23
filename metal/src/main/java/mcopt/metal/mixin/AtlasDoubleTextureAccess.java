package mcopt.metal.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** -Dmcopt.metal.atlasDouble: the texture and view everything samples (swapped between the atlas's two copies). */
@Mixin(TextureAtlas.class)
public interface AtlasDoubleTextureAccess {
	@Accessor("texture")
	void mcopt$adSetResources(TextureResources resources);

	@Accessor("textureManager")
	TextureManager mcopt$adManager();
}
