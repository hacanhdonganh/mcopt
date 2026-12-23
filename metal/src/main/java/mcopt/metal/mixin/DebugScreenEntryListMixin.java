package mcopt.metal.mixin;

import java.util.Map;
import mcopt.metal.FrameTimes;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * F3's defaults as Sodium sets them: a profile shows the render stats (chunks, entities, particles), memory and system specs
 * (the performance profile: chunk stats only), and the frame-time percentiles; the percentiles are on until turned off.
 */
@Mixin(DebugScreenEntryList.class)
abstract class DebugScreenEntryListMixin {
	@Shadow @Final private Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus> allStatuses;

	@Inject(method = "resetToProfile", at = @At("RETURN"), require = 0)
	private void mcopt$profile(DebugScreenProfile profile, CallbackInfo ci) {
		this.allStatuses.put(DebugScreenEntries.CHUNK_RENDER_STATS, DebugScreenEntryStatus.IN_OVERLAY);
		this.allStatuses.put(FrameTimes.ENTRY, DebugScreenEntryStatus.IN_OVERLAY);
		if (profile == DebugScreenProfile.PERFORMANCE) return;
		this.allStatuses.put(DebugScreenEntries.ENTITY_RENDER_STATS, DebugScreenEntryStatus.IN_OVERLAY);
		this.allStatuses.put(DebugScreenEntries.PARTICLE_RENDER_STATS, DebugScreenEntryStatus.IN_OVERLAY);
		this.allStatuses.put(DebugScreenEntries.MEMORY, DebugScreenEntryStatus.IN_OVERLAY);
		this.allStatuses.put(DebugScreenEntries.SYSTEM_SPECS, DebugScreenEntryStatus.IN_OVERLAY);
	}

	@Inject(method = "rebuildCurrentList", at = @At("HEAD"), require = 0)
	private void mcopt$percentilesOn(CallbackInfo ci) {
		this.allStatuses.putIfAbsent(FrameTimes.ENTRY, DebugScreenEntryStatus.IN_OVERLAY);
	}
}
