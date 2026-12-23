package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.animAll: in a managed atlas's tick (AnimAll), an animation whose sprite nothing showed since the last tick isn't drawn (its
 * frame still advances; a frame change it skips is owed), and one shown again draws its current frame at once (as AnimVisible's state).
 */
@Mixin(SpriteContents.AnimationState.class)
abstract class AnimAllStateMixin implements AnimAll.State {
	@Shadow
	private boolean isDirty;

	@Unique
	private @Nullable SpriteContents mcopt$allParent;
	/** Skipped this tick; a frame change was skipped and not drawn since. */
	@Unique
	private boolean mcopt$allOff, mcopt$allOwed;

	@Override
	public void mcopt$allParent(SpriteContents parent) {
		this.mcopt$allParent = parent;
	}

	@Inject(method = "tick", at = @At("TAIL"))
	private void mcopt$allVisible(CallbackInfo ci) {
		this.mcopt$allOff = false;
		if (!AnimAll.managing || this.mcopt$allParent == null) return;
		if (!AnimAll.active(this.mcopt$allParent)) {
			if (this.isDirty) this.mcopt$allOwed = true;
			this.isDirty = false;
			this.mcopt$allOff = true;
		} else {
			if (this.mcopt$allOwed) this.isDirty = true;  // (drawToAtlas then blits the current frame)
			this.mcopt$allOwed = false;
		}
	}

	@Inject(method = "needsToDraw", at = @At("HEAD"), cancellable = true)
	private void mcopt$allSkip(CallbackInfoReturnable<Boolean> cir) {
		if (this.mcopt$allOff) cir.setReturnValue(false);
	}
}
