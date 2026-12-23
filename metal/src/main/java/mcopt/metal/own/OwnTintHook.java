package mcopt.metal.own;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import org.jspecify.annotations.Nullable;

/** ClientLevel.calculateBlockTint's hook (OwnMeshTintMixin): our compile's OwnRegion blends, else null (vanilla). */
public final class OwnTintHook {
	private OwnTintHook() {
	}

	public static @Nullable Integer blend(ClientLevel level, BlockPos pos, ColorResolver resolver) {
		OwnRegion r = OwnRegion.current();
		if (r == null) return null;
		int dist = Minecraft.getInstance().options.biomeBlendRadius().get();
		return dist == 0 ? null : r.blendTint(level, pos, resolver, dist);
	}
}
