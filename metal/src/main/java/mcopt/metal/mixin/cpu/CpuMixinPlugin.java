package mcopt.metal.mixin.cpu;

import java.util.List;
import java.util.Set;
import mcopt.metal.cpu.Cpu;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** These mixins apply only when a -Dmcopt.cpu.* property turns their lever on, so by default the game is unchanged. */
public final class CpuMixinPlugin implements IMixinConfigPlugin {
	static {
		mcopt.metal.Profile.apply(); // before any flag is read
	}

	@Override public void onLoad(String mixinPackage) { }
	@Override public String getRefMapperConfig() { return null; }
	@Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		String name = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
		if (name.startsWith("Leash")) return Cpu.LEASH;
		if (name.startsWith("ModelCube")) return Boolean.getBoolean("mcopt.cpu.cube");
		if (name.startsWith("DynLight")) return Boolean.getBoolean("mcopt.cpu.dynLight") && present(targetClassName);
		if (name.startsWith("ParticleMove")) return Boolean.getBoolean("mcopt.cpu.particleMove");  // (before "Particle", which would take it)
		if (name.startsWith("Particle")) return Boolean.getBoolean("mcopt.cpu.particles");
		if (name.startsWith("ItemSideMerge")) return Boolean.getBoolean("mcopt.cpu.itemSides");  // (before "Item", which would take it)
		if (name.startsWith("Item")) return Boolean.getBoolean("mcopt.cpu.items") || Boolean.getBoolean("mcopt.own.int.animVisible") || Boolean.getBoolean("mcopt.cpu.animAll");  // (also AnimVisible's and AnimAll's marks)
		if (name.startsWith("SkySources")) return Boolean.getBoolean("mcopt.cpu.skySources");
		if (name.startsWith("SkyFluid")) return Boolean.getBoolean("mcopt.cpu.skyFluid");
		if (name.startsWith("CloudMesh")) return Boolean.getBoolean("mcopt.cpu.clouds");
		if (name.startsWith("Model")) return Cpu.MODEL;
		if (name.startsWith("Loading")) return Cpu.LOADING_FPS > 0;
		if (name.startsWith("Weather")) return Boolean.getBoolean("mcopt.cpu.weather");
		if (name.startsWith("FogOcclusion")) return Boolean.getBoolean("mcopt.cpu.fogOcclusion") || Boolean.getBoolean("mcopt.own.sphereFog");
		if (name.startsWith("BlockEntityCull")) return Boolean.getBoolean("mcopt.cpu.blockEntityCull");
		if (name.startsWith("SectionBudget")) return Integer.getInteger("mcopt.cpu.sectionBudgetUs", 0) > 0;
		if (name.startsWith("SectionQueue")) return Boolean.getBoolean("mcopt.cpu.sectionQueue");
		if (name.startsWith("SectionRing")) return Boolean.getBoolean("mcopt.cpu.sectionRing");
		if (name.startsWith("EntitySort")) return Boolean.getBoolean("mcopt.cpu.entitySort");
		if (name.startsWith("VertexSort")) return Boolean.getBoolean("mcopt.cpu.vertexSort");
		if (name.startsWith("BiomeColor")) return Boolean.getBoolean("mcopt.cpu.biomeColor");
		if (name.startsWith("VignetteOff")) return Boolean.getBoolean("mcopt.cpu.noVignette");
		if (name.startsWith("DirectionNearest")) return Boolean.getBoolean("mcopt.cpu.direction");
		if (name.startsWith("ShadowVertex")) return Boolean.getBoolean("mcopt.cpu.shadows");
		if (name.startsWith("MatrixVertex")) return Boolean.getBoolean("mcopt.cpu.matrixVertex");
		if (name.startsWith("DecalVertex")) return Boolean.getBoolean("mcopt.cpu.decal");
		if (name.startsWith("Intrinsics")) return Boolean.getBoolean("mcopt.cpu.intrinsics");
		if (name.startsWith("TintCache")) return Boolean.getBoolean("mcopt.cpu.tintCache");
		if (name.startsWith("QuadShape")) return Boolean.getBoolean("mcopt.cpu.quadShape");
		if (name.startsWith("AnimAll")) return Boolean.getBoolean("mcopt.cpu.animAll");
		if (name.startsWith("FluidCull")) return Boolean.getBoolean("mcopt.cpu.fluidCull");
		if (name.startsWith("FluidShape")) return Boolean.getBoolean("mcopt.cpu.fluidShape");
		if (name.startsWith("StagedDirect")) return Boolean.getBoolean("mcopt.cpu.stagedDirect");
		if (name.startsWith("StagedKeep")) return Integer.getInteger("mcopt.cpu.stagedKeep", 0) > 0;
		if (name.startsWith("MinimapReuse")) return mcopt.metal.cpu.MinimapReuse.ON && present(targetClassName);
		if (name.startsWith("Text")) return Boolean.getBoolean("mcopt.cpu.text");
		if (name.startsWith("MeshThreads")) return !System.getProperty("mcopt.cpu.meshThreads", "off").equals("off");
		return false;
	}

	/** Whether another mod's class is there: without that mod (or with a version that has no such class) its mixin stops the game at launch. */
	private static boolean present(String className) {
		return CpuMixinPlugin.class.getClassLoader().getResource(className.replace('.', '/') + ".class") != null;
	}

	@Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
	@Override public List<String> getMixins() { return null; }
	@Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }
	@Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }
}
