package mcopt.metal.mixin.cpu;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.sectionBudgetUs=N (0: off): when a row of chunks arrives, the game copies the blocks of every new section in view (each with
 * its neighbours, for the mesh workers) in one frame. Here a frame stops taking up new sections N microseconds after its first one (or a
 * quarter of the frame before, if that is longer, so that a slow frame rate doesn't slow the loading); the others stay dirty and the next
 * frames take them, nearest first as before. Sections that have a mesh already (changed blocks) are never put off.
 *
 * @relies SectionUpdateTracker.hasAllNeighbors only from LevelExtractor.extract: a section answered no stays dirty and is asked again in the
 *     next frame
 */
@Mixin(LevelExtractor.class)
abstract class SectionBudgetMixin {
	@Unique private static final long MCOPT$BUDGET = Integer.getInteger("mcopt.cpu.sectionBudgetUs", 0) * 1000L;
	@Unique private long mcopt$frame, mcopt$budget, mcopt$first;
	@Unique private boolean mcopt$spent;

	@Inject(method = "extract", at = @At("HEAD"))
	private void mcopt$begin(CallbackInfo ci) {
		long now = System.nanoTime();
		this.mcopt$budget = Math.max(MCOPT$BUDGET, Math.min((now - this.mcopt$frame) / 4, 8 * MCOPT$BUDGET));
		this.mcopt$frame = now;
		this.mcopt$first = 0;
		this.mcopt$spent = false;
	}

	// (asked only for sections with no mesh yet)
	@WrapOperation(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/SectionUpdateTracker;hasAllNeighbors(Lnet/minecraft/client/multiplayer/ClientLevel;J)Z"))
	private boolean mcopt$later(SectionUpdateTracker tracker, ClientLevel level, long section, Operation<Boolean> game) {
		if (this.mcopt$spent) return false;
		if (this.mcopt$first != 0 && System.nanoTime() - this.mcopt$first > this.mcopt$budget) {
			this.mcopt$spent = true;
			return false;
		}
		boolean ready = game.call(tracker, level, section);
		if (ready && this.mcopt$first == 0) this.mcopt$first = System.nanoTime();
		return ready;
	}
}
