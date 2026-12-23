package mcopt.metal.mixin;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import net.minecraft.client.gui.components.debug.DebugEntryMemory;
import net.minecraft.client.gui.components.debug.DebugGroups;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** F3's memory group gets the memory outside the Java heap (the JVM's own and direct buffers), as Sodium's "Off-Heap" line. */
@Mixin(DebugEntryMemory.class)
abstract class DebugEntryMemoryMixin {
	@Inject(method = "display", at = @At("RETURN"), require = 0)
	private void mcopt$offHeap(DebugScreenDisplayer displayer, Level level, LevelChunk clientChunk, LevelChunk serverChunk, CallbackInfo ci) {
		long bytes = ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed();
		for (BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) bytes += Math.max(0, pool.getMemoryUsed());
		displayer.addToGroup(DebugGroups.MEMORY, "Off-Heap: +" + (bytes >> 20) + "MB");
	}
}
