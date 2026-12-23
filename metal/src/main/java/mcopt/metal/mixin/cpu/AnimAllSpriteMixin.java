package mcopt.metal.mixin.cpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.animAll: when a sprite was last shown; its animation state knows it, if that state is vanilla's own class (Sodium's scan:
 * a mod's state animates as vanilla).
 */
@Mixin(SpriteContents.class)
abstract class AnimAllSpriteMixin implements AnimAll.Sprite {
	@Unique
	private int mcopt$shownAt = Integer.MIN_VALUE;

	@Override
	public int mcopt$shownAt() {
		return this.mcopt$shownAt;
	}

	@Override
	public void mcopt$shownAt(int tick) {
		this.mcopt$shownAt = tick;
	}

	@Inject(method = "createAnimationState", at = @At("RETURN"))
	private void mcopt$allParent(GpuBufferSlice uboSlice, int spriteUboSize, CallbackInfoReturnable<SpriteContents.AnimationState> cir) {
		SpriteContents.AnimationState state = cir.getReturnValue();
		if (state != null && state.getClass() == SpriteContents.AnimationState.class) ((AnimAll.State) state).mcopt$allParent((SpriteContents) (Object) this);
	}
}
