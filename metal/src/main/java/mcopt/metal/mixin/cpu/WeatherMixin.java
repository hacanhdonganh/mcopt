package mcopt.metal.mixin.cpu;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.weather: rain and snow columns looked up once a tick, not every frame. Vanilla's extractRenderState walks every
 * column within the weather radius each frame (441 at radius 10): the motion-blocking height, the biome's precipitation, a
 * seeded random and the light (which mods like LambDynLights make dearer still), though all of it changes only with the game
 * tick, the camera's block or the radius. Here those are kept from the last walk until one of them changes; each frame only
 * makes the columns from them with that frame's partial tick, by vanilla's own arithmetic, so the columns are the ones vanilla
 * would make in that tick. What the frame-to-frame motion of the rain needs (the texture offsets) is still per frame.
 *
 * @relies net.minecraft.client.renderer.WeatherEffectRenderer.createRainColumnInstance: the columns are made by the same arithmetic here
 * @relies net.minecraft.client.renderer.WeatherEffectRenderer.createSnowColumnInstance: the columns are made by the same arithmetic here
 */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherMixin {
	/** The walk's key: level, camera block, radius, game tick. */
	@Unique private java.lang.ref.WeakReference<ClientLevel> mcopt$level = new java.lang.ref.WeakReference<>(null); // (weak: not kept past its world)
	@Unique private int mcopt$camX, mcopt$camY, mcopt$camZ, mcopt$radius = -1;
	@Unique private long mcopt$tick = Long.MIN_VALUE;
	/** The columns with weather, in vanilla's order: x, z, bottom, top, light (snow: brightened), and the random draws they use. */
	@Unique private int mcopt$count;
	@Unique private int[] mcopt$x = new int[0], mcopt$z = new int[0], mcopt$y0 = new int[0], mcopt$y1 = new int[0], mcopt$light = new int[0];
	@Unique private boolean[] mcopt$snow = new boolean[0];
	@Unique private float[] mcopt$speed = new float[0];
	@Unique private double[] mcopt$d1 = new double[0], mcopt$g1 = new double[0], mcopt$d2 = new double[0], mcopt$g2 = new double[0];

	@Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
	private void mcopt$cachedColumns(ClientLevel level, float partialTicks, Vec3 cameraPos, WeatherRenderState renderState, CallbackInfo ci) {
		ci.cancel();
		renderState.intensity = level.getRainLevel(partialTicks);
		if (renderState.intensity <= 0.0F) return;
		renderState.radius = Minecraft.getInstance().options.weatherRadius().get();
		int camX = Mth.floor(cameraPos.x), camY = Mth.floor(cameraPos.y), camZ = Mth.floor(cameraPos.z);
		long ticks = level.getGameTime();
		if (level != this.mcopt$level.get() || camX != this.mcopt$camX || camY != this.mcopt$camY || camZ != this.mcopt$camZ || renderState.radius != this.mcopt$radius
			|| ticks != this.mcopt$tick) {
			this.mcopt$walk(level, camX, camY, camZ, renderState.radius);
			this.mcopt$level = new java.lang.ref.WeakReference<>(level);
			this.mcopt$camX = camX;
			this.mcopt$camY = camY;
			this.mcopt$camZ = camZ;
			this.mcopt$radius = renderState.radius;
			this.mcopt$tick = ticks;
		}
		// vanilla's createRainColumnInstance / createSnowColumnInstance, from the kept draws
		int wrappedTicks = (int) (ticks & 131071L);
		for (int i = 0; i < this.mcopt$count; i++) {
			int x = this.mcopt$x[i], z = this.mcopt$z[i];
			if (!this.mcopt$snow[i]) {
				int tickOffset = x * x * 3121 + x * 45238971 + z * z * 418711 + z * 13761 & 0xFF;
				float textureOffset = -(wrappedTicks + tickOffset + partialTicks) / 32.0F * this.mcopt$speed[i];
				float wrappedTextureOffset = textureOffset % 32.0F;
				renderState.rainColumns.add(new WeatherEffectRenderer.ColumnInstance(x, z, this.mcopt$y0[i], this.mcopt$y1[i], 0.0F, wrappedTextureOffset, this.mcopt$light[i]));
			} else {
				float time = wrappedTicks + partialTicks;
				float u = (float) (this.mcopt$d1[i] + time * 0.01F * (float) this.mcopt$g1[i]);
				float v = (float) (this.mcopt$d2[i] + time * (float) this.mcopt$g2[i] * 0.001F);
				float vOffset = -((float) (ticks & 511L) + partialTicks) / 512.0F;
				renderState.snowColumns.add(new WeatherEffectRenderer.ColumnInstance(x, z, this.mcopt$y0[i], this.mcopt$y1[i], u, vOffset + v, this.mcopt$light[i]));
			}
		}
	}

	/** Vanilla's column walk (extractRenderState's loops), keeping what each column needs instead of making it. */
	@Unique
	private void mcopt$walk(ClientLevel level, int camX, int camY, int camZ, int radius) {
		int side = 2 * radius + 1, cap = side * side;
		if (this.mcopt$x.length < cap) {
			this.mcopt$x = new int[cap];
			this.mcopt$z = new int[cap];
			this.mcopt$y0 = new int[cap];
			this.mcopt$y1 = new int[cap];
			this.mcopt$light = new int[cap];
			this.mcopt$snow = new boolean[cap];
			this.mcopt$speed = new float[cap];
			this.mcopt$d1 = new double[cap];
			this.mcopt$g1 = new double[cap];
			this.mcopt$d2 = new double[cap];
			this.mcopt$g2 = new double[cap];
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		RandomSource random = RandomSource.createThreadLocalInstance();
		int n = 0;
		for (int z = camZ - radius; z <= camZ + radius; z++) {
			for (int x = camX - radius; x <= camX + radius; x++) {
				int terrainHeight = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
				int y0 = Math.max(camY - radius, terrainHeight);
				int y1 = Math.max(camY + radius, terrainHeight);
				if (y1 - y0 == 0) continue;
				Biome.Precipitation precipitation = level.getPrecipitationAt(pos.set(x, camY, z));
				if (precipitation == Biome.Precipitation.NONE) continue;
				int seed = x * x * 3121 + x * 45238971 ^ z * z * 418711 + z * 13761;
				random.setSeed(seed);
				int lightCoords = LightCoordsUtil.getLightCoords(level, pos.set(x, Math.max(camY, terrainHeight), z));
				this.mcopt$x[n] = x;
				this.mcopt$z[n] = z;
				this.mcopt$y0[n] = y0;
				this.mcopt$y1[n] = y1;
				if (precipitation == Biome.Precipitation.RAIN) {
					this.mcopt$snow[n] = false;
					this.mcopt$light[n] = lightCoords;
					this.mcopt$speed[n] = 3.0F + random.nextFloat();
				} else {
					this.mcopt$snow[n] = true;
					this.mcopt$light[n] = LightCoordsUtil.pack((LightCoordsUtil.block(lightCoords) * 3 + 15) / 4, (LightCoordsUtil.sky(lightCoords) * 3 + 15) / 4);
					// (vanilla's draw order: u's double then gaussian, then v's)
					this.mcopt$d1[n] = random.nextDouble();
					this.mcopt$g1[n] = random.nextGaussian();
					this.mcopt$d2[n] = random.nextDouble();
					this.mcopt$g2[n] = random.nextGaussian();
				}
				n++;
			}
		}
		this.mcopt$count = n;
	}
}
