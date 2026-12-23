package mcopt.metal.mixin.own;

import mcopt.metal.own.AnimVisible;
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
 * -Dmcopt.own.int.animVisible: in the blocks atlas's tick, an animation whose sprite nothing showed since the last tick isn't drawn
 * (its frame still advances; a frame change it skips is owed), and one that is shown again draws its current frame at once.
 */
@Mixin(SpriteContents.AnimationState.class)
abstract class OwnAnimVisibleStateMixin implements AnimVisible.State {
	@Shadow
	private boolean isDirty;

	@Unique
	private @Nullable SpriteContents mcopt$parent;
	/** Skipped this tick (needsToDraw false, interpolated ones too); a frame change was skipped and not drawn since. */
	@Unique
	private boolean mcopt$off, mcopt$owed;

	@Override
	public void mcopt$parent(SpriteContents parent) {
		this.mcopt$parent = parent;
	}

	@Inject(method = "tick", at = @At("TAIL"))
	private void mcopt$visible(CallbackInfo ci) {
		this.mcopt$off = false;
		if (!AnimVisible.managing || this.mcopt$parent == null) return;
		if (!AnimVisible.active(this.mcopt$parent)) {
			if (this.isDirty) this.mcopt$owed = true;
			this.isDirty = false;
			this.mcopt$off = true;
		} else {
			if (this.mcopt$owed) this.isDirty = true;  // (drawToAtlas then blits the current frame)
			this.mcopt$owed = false;
		}
	}

	@Inject(method = "needsToDraw", at = @At("HEAD"), cancellable = true)
	private void mcopt$skip(CallbackInfoReturnable<Boolean> cir) {
		if (this.mcopt$off) cir.setReturnValue(false);
	}
}
