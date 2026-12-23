package mcopt.metal.mixin.own;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import mcopt.metal.own.AnimVisible;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.own.int.animVisible: a sprite's bit in AnimVisible's index and when it was last shown; its animation state knows it. */
@Mixin(SpriteContents.class)
abstract class OwnAnimVisibleSpriteMixin implements AnimVisible.Sprite {
	@Unique
	private int mcopt$animIndex = -1;
	@Unique
	private int mcopt$seen = Integer.MIN_VALUE;

	@Override
	public int mcopt$animIndex() {
		return this.mcopt$animIndex;
	}

	@Override
	public void mcopt$animIndex(int index) {
		this.mcopt$animIndex = index;
	}

	@Override
	public int mcopt$seen() {
		return this.mcopt$seen;
	}

	@Override
	public void mcopt$see(int tick) {
		this.mcopt$seen = tick;
	}

	@Inject(method = "createAnimationState", at = @At("RETURN"))
	private void mcopt$parent(GpuBufferSlice uboSlice, int spriteUboSize, CallbackInfoReturnable<SpriteContents.AnimationState> cir) {
		SpriteContents.AnimationState state = cir.getReturnValue();
		if (state != null) ((AnimVisible.State) state).mcopt$parent((SpriteContents) (Object) this);
	}
}
