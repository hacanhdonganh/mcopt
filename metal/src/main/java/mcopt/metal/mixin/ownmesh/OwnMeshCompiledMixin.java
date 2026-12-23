package mcopt.metal.mixin.ownmesh;

import mcopt.metal.own.OwnQuadHolder;
import mcopt.metal.own.OwnQuads;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.own.mesh=true: the compiled mesh holds its compile's own quads until the upload hook (OwnRenderSectionMixin) has put
 * each own layer into the arena, on the same worker, in the same task.
 */
@Mixin(CompiledSectionMesh.class)
abstract class OwnMeshCompiledMixin implements OwnQuadHolder, mcopt.metal.own.AnimVisible.MeshMask {
	@Unique
	private @Nullable OwnQuads mcopt$quads;
	/** (-Dmcopt.own.int.animVisible) the animated sprites this mesh's quads use; a mesh vanilla's compile made: all of them. */
	@Unique
	private mcopt.metal.own.AnimVisible.@Nullable Mask mcopt$animMask;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void mcopt$ownQuads(TranslucencyPointOfView translucencyPointOfView, SectionCompiler.Results results, long compileTaskStartTimeNs, CallbackInfo ci) {
		this.mcopt$quads = ((OwnQuadHolder) (Object) results).mcopt$quads();
		if (mcopt.metal.own.AnimVisible.ON) {
			this.mcopt$animMask = this.mcopt$quads != null ? this.mcopt$quads.animMask()
				: results.renderedLayers.isEmpty() ? null : new mcopt.metal.own.AnimVisible.Mask(null, null);
		}
	}

	@Override
	public mcopt.metal.own.AnimVisible.@Nullable Mask mcopt$animMask() {
		return this.mcopt$animMask;
	}

	@Override
	public @Nullable OwnQuads mcopt$quads() {
		return this.mcopt$quads;
	}

	@Override
	public void mcopt$setQuads(@Nullable OwnQuads quads) {
		this.mcopt$quads = quads;
	}
}
