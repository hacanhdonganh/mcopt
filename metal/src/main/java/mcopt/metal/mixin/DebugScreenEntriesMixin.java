package mcopt.metal.mixin;

import mcopt.metal.FrameTimes;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Registers F3's frame-time percentiles entry (FrameTimes), so the debug options screen can turn it on and off. */
@Mixin(DebugScreenEntries.class)
abstract class DebugScreenEntriesMixin {
	@Inject(method = "bootstrap", at = @At("TAIL"))
	private static void mcopt$register(WritableRegistry<DebugScreenEntry> registry, CallbackInfo ci) {
		Registry.register(registry, FrameTimes.ENTRY, new FrameTimes.Entry());
	}
}
