package mcopt.metal.mixin.own;

import java.nio.ByteBuffer;
import mcopt.metal.own.OwnTerrain;
import mcopt.metal.own.SectionVertices;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A compiled section's solid and cutout layers go to our arena on the worker that meshed them (vanilla's uber buffers and their
 * staging copy are skipped for those layers), and the section's mesh changes reach our section table.
 *
 * @relies SectionRenderDispatcher$RenderSection$CompileTask.doTask: compile, a new CompiledSectionMesh, addSectionBuffersToUberBuffer for each
 *     layer, on one worker
 * @relies SectionRenderDispatcher$RenderSection.checkSectionMesh: sets the mesh once every layer is uploaded and releases the one it replaces
 * @relies SectionRenderDispatcher$RenderSection.setSectionMesh only from SectionRenderDispatcher$RenderSection$CompileTask.doTask,
 *     SectionRenderDispatcher$RenderSection.checkSectionMesh: every mesh a section gets reaches our table here
 * @relies SectionRenderDispatcher$RenderSection.releaseSectionMesh only from SectionRenderDispatcher$RenderSection$CompileTask.doTask,
 *     SectionRenderDispatcher$RenderSection.checkSectionMesh, SectionRenderDispatcher$RenderSection.reset: every mesh replaced comes through here,
 *     so its place in the arena is freed once
 * @relies SectionRenderDispatcher$RenderSection.addSectionBuffersToUberBuffer only from
 *     SectionRenderDispatcher$RenderSection$CompileTask.doTask, SectionRenderDispatcher$RenderSection$ResortTransparencyTask.doTask: no other
 *     upload of a section's layers
 * @relies SectionRenderDispatcher$RenderSection.index written only from SectionRenderDispatcher$RenderSection.<init>: our section table goes
 *     by it
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class OwnRenderSectionMixin {
	@Shadow
	@Final
	public int index;
	@Shadow
	private long uploadedTime;
	@Shadow
	@Final
	private BlockPos.MutableBlockPos renderOrigin;
	@Shadow
	@Final
	SectionRenderDispatcher this$0;

	@Shadow
	public abstract SectionMesh getSectionMesh();

	@Shadow
	private void checkSectionMesh(CompiledSectionMesh compiledSectionMesh) {
	}

	@Shadow
	private void releaseSectionMesh(SectionMesh oldMesh) {
	}

	@Inject(method = "addSectionBuffersToUberBuffer", at = @At("HEAD"), cancellable = true)
	private void mcopt$ownStore(ChunkSectionLayer layer, CompiledSectionMesh key, @Nullable ByteBuffer vertexBuffer, @Nullable ByteBuffer indexBuffer,
		CallbackInfoReturnable<Boolean> cir) {
		OwnTerrain own = OwnTerrain.get();
		if (own == null || !OwnTerrain.takes(layer) || key.getSectionDraw(layer) == null) return;
		mcopt.metal.own.OwnQuads quads = key instanceof mcopt.metal.own.OwnQuadHolder h ? h.mcopt$quads() : null;
		boolean packed = vertexBuffer != null && quads == null;
		if (packed) vertexBuffer = SectionVertices.expand(vertexBuffer, layer, key.getSectionDraw(layer).indexCount() / 6);
		try {
			if (layer == ChunkSectionLayer.TRANSLUCENT) {
				if (indexBuffer == null) return;  // (vanilla always sorts translucent quads)
				if (vertexBuffer == null) {
					// a resort: only the order changes; vanilla marks nothing for it either
					own.resorted(key, indexBuffer);
					cir.setReturnValue(true);
					return;
				}
				if (mcopt.metal.own.OwnTopo.ON || mcopt.metal.own.OwnSplit.ON) {
					net.minecraft.world.phys.Vec3 cam = ((OwnTopoCameraAccess) this.this$0).mcopt$cameraPosition().get();
					if (cam != null) {
						own.storeTranslucent(key, vertexBuffer, indexBuffer, cam.x - this.renderOrigin.getX(), cam.y - this.renderOrigin.getY(), cam.z - this.renderOrigin.getZ());
					} else {
						own.storeTranslucent(key, vertexBuffer, indexBuffer);
					}
				} else {
					own.storeTranslucent(key, vertexBuffer, indexBuffer);
				}
			} else {
				if (vertexBuffer == null) return;
				// -Dmcopt.own.mesh: our mesher's quads (the MeshData is a placeholder)
				if (quads != null) {
					own.storeQuads(key, layer, quads.layers[layer == ChunkSectionLayer.SOLID ? 0 : 1]);
					own.storeTieGroups(key, quads.groups());  // (-Dmcopt.own.mesh.tieGroups; the same array for both layers' calls)
				} else {
					own.store(key, layer, vertexBuffer);
				}
			}
		} finally {
			if (packed) MemoryUtil.memFree(vertexBuffer);
		}
		this.this$0.lock();
		try {
			// OwnLife (-Dmcopt.own.int.lifeFix): a compile cancelled by a reset or a newer compile doesn't publish; its mesh is released
			if (mcopt.metal.own.OwnLife.ON) {
				Object task = mcopt.metal.own.OwnLife.task();
				if (task instanceof OwnIntSectionTaskAccess t && t.mcopt$cancelled()) {
					this.releaseSectionMesh(key);
					cir.setReturnValue(true);
					return;
				}
			}
			key.setVertexBufferUploaded(layer);
			key.setIndexBufferUploaded(layer);
			this.checkSectionMesh(key);
		} finally {
			this.this$0.unlock();
		}
		cir.setReturnValue(true);
	}

	@Inject(method = "setSectionMesh", at = @At("RETURN"))
	private void mcopt$ownPublished(SectionMesh sectionMesh, CallbackInfoReturnable<SectionMesh> cir) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null) own.published(this.index, sectionMesh, this.renderOrigin.getX(), this.renderOrigin.getY(), this.renderOrigin.getZ(), this.uploadedTime);
		if (mcopt.metal.own.AnimVisible.ON) mcopt.metal.own.AnimVisible.meshSet((SectionRenderDispatcher.RenderSection) (Object) this, sectionMesh);
	}

	@Inject(method = "reset", at = @At("TAIL"))
	private void mcopt$ownCleared(CallbackInfo ci) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null) own.cleared(this.index);
		if (mcopt.metal.own.AnimVisible.ON) mcopt.metal.own.AnimVisible.meshSet((SectionRenderDispatcher.RenderSection) (Object) this, null);
	}

	@Inject(method = "releaseSectionMesh", at = @At("HEAD"))
	private void mcopt$ownReleased(SectionMesh oldMesh, CallbackInfo ci) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null) own.released(oldMesh);
	}
}
