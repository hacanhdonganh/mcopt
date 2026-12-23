package mcopt.metal.mixin.own;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Our own near terrain's mixins apply only with -Dmcopt.own=true and without Sodium (which replaces the same renderer): without
 * the switch the game is byte-for-byte what it is without them. Reads the property itself so nothing of mcopt.metal.own loads
 * before the game does.
 */
public final class OwnMixinPlugin implements IMixinConfigPlugin {
	static {
		mcopt.metal.Profile.apply(); // before any flag is read
	}

	private static final boolean ENABLED = Boolean.getBoolean("mcopt.own") && !FabricLoader.getInstance().isModLoaded("sodium");

	@Override
	public void onLoad(String mixinPackage) {
		if (Boolean.getBoolean("mcopt.own") && !ENABLED) System.out.println("mcopt-own: Sodium is loaded, our near terrain stays off");
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName.endsWith(".OwnAnimFlushMixin") || mixinClassName.endsWith(".OwnAnimFlushFrameMixin")) return ENABLED && Boolean.getBoolean("mcopt.own.int.animOnePass");
		if (mixinClassName.endsWith(".OwnAtlasWriteMixin")) return ENABLED && Boolean.getBoolean("mcopt.own.int.atlasWrite");
		if (mixinClassName.contains(".OwnAnimVisible")) return ENABLED && Boolean.getBoolean("mcopt.own.int.animVisible") && "true".equals(System.getProperty("mcopt.own.int.visible"))
			&& "true".equals(System.getProperty("mcopt.own.mesh"));  // (AnimVisible.ON's conditions, read without loading it)
		if (mixinClassName.endsWith(".OwnAnimCopyMixin")) return ENABLED && (Boolean.getBoolean("mcopt.own.int.animCopy") || Boolean.getBoolean("mcopt.own.int.animOnePass"));
		if (mixinClassName.endsWith(".OwnTStaticMixin")) return ENABLED && (Boolean.getBoolean("mcopt.own.mesh.tStatic") || Boolean.getBoolean("mcopt.own.mesh.tPlanes") || Boolean.getBoolean("mcopt.own.mesh.tTopo"));
		if (mixinClassName.endsWith(".OwnTopoCameraAccess")) return ENABLED && Boolean.getBoolean("mcopt.own.mesh.tTopo");
		if (mixinClassName.endsWith(".OwnIntEntityCullMixin") || mixinClassName.endsWith(".OwnIntEntityBoxInvoker")) return ENABLED && Boolean.getBoolean("mcopt.own.int.entityCull") && "true".equals(System.getProperty("mcopt.own.int.visible"));
		return ENABLED;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
