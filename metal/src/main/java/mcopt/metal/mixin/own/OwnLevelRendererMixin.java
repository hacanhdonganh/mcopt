package mcopt.metal.mixin.own;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import mcopt.metal.own.OwnTerrain;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draw opaque terrain and optionally classic translucency through Metal. Improved transparency keeps vanilla's passes. */
@Mixin(LevelRenderer.class)
abstract class OwnLevelRendererMixin {
	@Shadow
	@Final
	private LevelRenderState levelRenderState;
	@Shadow
	@Final
	private OptionsRenderState optionsRenderState;
	@Shadow
	private @Nullable ViewArea viewArea;

	@Inject(method = "render", at = @At("HEAD"))
	private void mcopt$ownInit(CallbackInfo ci) {
		OwnTerrain.init();
	}

	@Redirect(method = "executeSolid", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V"))
	private void mcopt$ownOpaque(ChunkSectionsToRender sections, ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.@Nullable ImprovedFogTextures fog, boolean wireframe, boolean improvedFog) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null && group == ChunkSectionLayerGroup.OPAQUE && !wireframe && this.viewArea != null
			&& own.drawOpaque(this.levelRenderState.cameraRenderState, this.viewArea.getViewDistance(), Util.toMillis(this.optionsRenderState.chunkSectionFadeInTime),
				sampler, atlas, ((LevelRenderer) (Object) this).visibleSections())) {
			return;
		}
		sections.renderGroup(group, renderPass, sampler, atlas, fog, wireframe, improvedFog);
	}

	@Redirect(method = "executeClassicTransparency", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V"))
	private void mcopt$ownTranslucent(ChunkSectionsToRender sections, ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.@Nullable ImprovedFogTextures fog, boolean wireframe, boolean improvedFog) {
		OwnTerrain own = OwnTerrain.get();
		if (own != null && OwnTerrain.TRANSLUCENT && group == ChunkSectionLayerGroup.TRANSLUCENT && !wireframe
			&& own.drawTranslucent(this.levelRenderState.cameraRenderState, Util.toMillis(this.optionsRenderState.chunkSectionFadeInTime), sampler, atlas,
				((LevelRenderer) (Object) this).visibleSections())) {
			return;
		}
		sections.renderGroup(group, renderPass, sampler, atlas, fog, wireframe, improvedFog);
	}
}
