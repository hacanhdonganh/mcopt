package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.animAll: the textures tick (every atlas's animation tick runs inside it) counts for AnimAll. */
@Mixin(AtlasManager.class)
abstract class AnimAllTexturesMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void mcopt$allTick(CallbackInfo ci) {
		AnimAll.texturesTick();
	}
}
