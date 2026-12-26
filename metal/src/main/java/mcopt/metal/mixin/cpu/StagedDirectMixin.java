package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.nio.ByteBuffer;
import java.util.List;
import mcopt.metal.MetalBridge;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.stagedDirect=true: StagedVertexBuffer (entities, items, particles, GUI) copies its vertices and sorted indices into the
 * vertex and index buffers themselves. Vanilla copies them into a mapped staging buffer and records a GPU copy from there; our buffers
 * are the CPU's memory too, and the pool hands out only buffers the GPU is done with (checked: otherwise vanilla's way). Same bytes at
 * the same offsets.
 *
 * @relies StagedVertexBuffer$GpuBufferPool.tryRecycleBuffers: only buffers whose fence has passed become available
 * @relies StagedVertexBuffer$GpuBufferPool.acquire only from StagedVertexBuffer.upload, StagedVertexBuffer.uploadDrawsToBuffers: no other
 *     holder of the pool's buffers
 */
@Mixin(StagedVertexBuffer.class)
abstract class StagedDirectMixin {
	@Shadow
	private static CompactVectorArray decodeSortingPoints(StagedVertexBuffer.Draw draw) {
		throw new AssertionError();
	}

	@Inject(method = "uploadDrawsToBuffers", at = @At("HEAD"), cancellable = true)
	private void mcopt$direct(GpuDevice device, List<StagedVertexBuffer.Draw> draws, GpuBuffer vertexBuffer, GpuBuffer indexBuffer, int vertexBytes,
		int indexBytes, CallbackInfo ci) {
		long vertices = MetalBridge.idleAddress(vertexBuffer), indices = indexBuffer == null ? 0 : MetalBridge.idleAddress(indexBuffer);
		if (vertices == 0 || vertexBuffer.size() < vertexBytes || indexBuffer != null && (indices == 0 || indexBuffer.size() < indexBytes)) return;
		ByteBuffer indexView = indexBuffer == null ? null : MemoryUtil.memByteBuffer(indices, indexBytes);
		for (int i = 0, n = draws.size(); i < n; i++) {
			StagedVertexBuffer.Draw draw = draws.get(i);
			if (draw.isEmpty()) continue;
			StagedDirectDrawAccess d = (StagedDirectDrawAccess) draw;
			long to = vertices + d.mcopt$vertexOffset();
			for (ByteBufferBuilder.Result slice : d.mcopt$slices()) {
				ByteBuffer from = slice.byteBuffer();
				MemoryUtil.memCopy(MemoryUtil.memAddress(from), to, from.remaining());
				to += from.remaining();
			}
			if (indexView != null && d.mcopt$sorting() != null) {
				MeshData.SortState sort = new MeshData.SortState(decodeSortingPoints(draw), d.mcopt$indexType());
				indexView.position(d.mcopt$indexOffset());
				sort.writeSortedIndexBuffer(indexView, d.mcopt$sorting());
			}
			d.mcopt$freeVertexData();
		}
		ci.cancel();
	}
}
