package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.SectionRing;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** -Dmcopt.cpu.sectionRing (SectionRing): a step of the camera's section sets only the slots of the columns new in range. */
@Mixin(RotatingSectionStorage.class)
abstract class SectionRingMixin {
	@Shadow @Final private int radius;
	@Shadow @Final private int minY;
	@Shadow @Final private int sectionGridSizeY;
	@Shadow @Final private int sectionGridSizeXZ;
	@Shadow private SectionPos centerSectionPos;

	@Inject(method = "repositionCenter", at = @At("HEAD"), cancellable = true)
	private void mcopt$step(SectionPos to, CallbackInfoReturnable<Boolean> cir) {
		SectionPos from = this.centerSectionPos;
		if (to.equals(from) || !SectionRing.overlaps(from, to, this.sectionGridSizeXZ)) return;
		this.centerSectionPos = to;
		SectionRing.step((RotatingSectionStorage<?>) (Object) this, from, to, this.radius, this.sectionGridSizeXZ, this.minY, this.sectionGridSizeY);
		cir.setReturnValue(true);
	}
}
