package mcopt.metal;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import mcopt.metal.mixin.AtlasDoubleAtlasAccess;
import mcopt.metal.mixin.AtlasDoubleStateAccess;
import mcopt.metal.mixin.AtlasDoubleTextureAccess;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureResources;

/**
 * -Dmcopt.metal.atlasDouble: the blocks atlas double-buffered (2048^2, 5 mips: ~22 MB more); with -Dmcopt.metal.atlasDoubleAll every atlas
 * with animated sprites.
 *
 * On a tick that animates, vanilla redraws the animated sprites into the atlas; the previous frame (still on the GPU) samples that atlas,
 * so the write waits for it to finish, and this frame's main pass waits behind the write: the frame loses its overlap with the previous one
 * (with -Dmcopt.metal.lazyClears and -Dmcopt.metal.lightmapDouble, the last of the three such waits). Here the atlas has two copies: a tick's
 * animation passes (vanilla's own, unchanged) draw into the copy nothing in flight samples, and only work recorded after the swap binds it.
 *
 * Keeping the spare current: each copy carries the sprites drawn into the other copy since it was last current (its stale set). On a tick
 * that draws, vanilla's own passes draw into the spare (its per-mip views stand in for the atlas's) this tick's sprites plus the spare's stale
 * ones (their dirty flag set for the upload, so vanilla's draw runs: a non-interpolated sprite that isn't dirty now still shows the frame it
 * was last drawn with, so it writes the same pixels it wrote into the other copy; interpolated ones draw every tick anyway); then the spare
 * becomes the atlas's texture and view. No copies, so nothing in the tick's work touches the copy the previous frame samples. Exact: every
 * change to the atlas after its upload is an animation draw, and the spare gets every draw the other copy got, with the same result.
 */
public final class AtlasDouble {
	public static final boolean ON = Boolean.getBoolean("mcopt.metal.atlasDouble");

	private static final class State {
		final TextureResources[] resources = new TextureResources[2];
		final GpuTexture[] tex = new GpuTexture[2];
		final GpuTextureView[] view = new GpuTextureView[2];
		final GpuTextureView[][] mips = new GpuTextureView[2][];
		boolean[][] stale;
		List<TextureAtlasSprite> sprites;
		int cur, maxMip, width, height;
		boolean[] drawn, forced;
	}

	private static final Map<TextureAtlas, State> STATES = new WeakHashMap<>();

	private AtlasDouble() {
	}

	/** -Dmcopt.metal.atlasDoubleAll: every atlas with animated sprites double-buffered (gui, particles, ...), not only the blocks atlas. */
	private static final boolean ALL = Boolean.getBoolean("mcopt.metal.atlasDoubleAll");

	private static void setTexture(TextureAtlas atlas, TextureResources resources) {
		AtlasDoubleTextureAccess access = (AtlasDoubleTextureAccess) atlas;
		access.mcopt$adSetResources(resources);
		// 26.4 caches an external handle separately from the atlas field.
		access.mcopt$adManager().registerProvider(atlas.location(), new ExternalTextureProvider(resources));
	}

	private static boolean blocks(TextureAtlas atlas) {
		return atlas.location().getPath().endsWith("atlas/blocks.png");
	}

	/** After the atlas's upload: the second copy made and filled with a full copy of the first. */
	public static void uploaded(TextureAtlas atlas) {
		AtlasDoubleAtlasAccess a = (AtlasDoubleAtlasAccess) atlas;
		if (ALL ? a.mcopt$adSprites().stream().noneMatch(TextureAtlasSprite::isAnimated) : !blocks(atlas)) return;
		State s = new State();
		GpuDevice device = RenderSystem.getDevice();
		s.resources[0] = atlas.getTexture();
		s.tex[0] = s.resources[0].texture();
		s.view[0] = s.resources[0].textureView();
		s.mips[0] = a.mcopt$adMipViews();
		s.maxMip = a.mcopt$adMaxMip();
		s.width = a.mcopt$adWidth();
		s.height = a.mcopt$adHeight();
		GpuTexture t0 = s.tex[0];
		s.tex[1] = device.createTexture(() -> "mcopt atlas second copy " + atlas.location(), t0.usage() | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC,
			t0.getFormat(), s.width, s.height, 1, s.maxMip + 1);
		s.view[1] = device.createTextureView(s.tex[1]);
		s.resources[1] = new TextureResources(s.tex[1], s.view[1], s.resources[0].sampler(), s.resources[0].dumpModifier());
		s.mips[1] = new GpuTextureView[s.maxMip + 1];
		for (int m = 0; m <= s.maxMip; m++) s.mips[1][m] = device.createTextureView(s.tex[1], m, 1);
		CommandEncoder encoder = device.createCommandEncoder();
		for (int m = 0; m <= s.maxMip; m++) encoder.copyTextureToTexture(s.tex[0], s.tex[1], m, 0, 0, 0, 0, Math.max(1, s.width >> m), Math.max(1, s.height >> m));
		s.sprites = new ArrayList<>();
		for (TextureAtlasSprite sp : a.mcopt$adSprites()) if (sp.isAnimated()) s.sprites.add(sp);
		s.stale = new boolean[2][s.sprites.size()];
		STATES.put(atlas, s);
		long bytes = 0;
		for (int m = 0; m <= s.maxMip; m++) bytes += (long) Math.max(1, s.width >> m) * Math.max(1, s.height >> m) * t0.getFormat().blockSize();
		if (Log.ON) System.out.println("mcopt-metal: atlas double-buffered: " + atlas.location() + " " + s.width + "x" + s.height + ", " + (s.maxMip + 1) + " mips, second copy "
			+ bytes / 1024 + " KB, " + s.sprites.size() + " animated sprites");
	}

	/** Before the atlas's clearTextureData: vanilla's own copy back in place (it closes that), ours closed here. */
	public static void release(TextureAtlas atlas) {
		State s = STATES.remove(atlas);
		if (s == null) return;
		setTexture(atlas, s.resources[0]);
		((AtlasDoubleAtlasAccess) atlas).mcopt$adSetMipViews(s.mips[0]);
		for (GpuTextureView v : s.mips[1]) v.close();
		s.view[1].close();
		s.tex[1].close();
	}

	/** Head of uploadAnimationFrames: catch the spare up, point vanilla's animation passes at it. */
	public static void before(TextureAtlas atlas) {
		if (takenOver.test(atlas)) return;
		State s = STATES.get(atlas);
		if (s == null) return;
		List<SpriteContents.AnimationState> states = ((AtlasDoubleAtlasAccess) atlas).mcopt$adStates();
		s.drawn = null;
		if (states.size() != s.sprites.size()) return;
		boolean any = false;
		boolean[] drawn = new boolean[states.size()];
		for (int i = 0; i < drawn.length; i++) any |= drawn[i] = states.get(i).needsToDraw();
		if (!any) return;  // vanilla draws nothing: no swap
		int spare = 1 - s.cur;
		// the spare lacks the sprites drawn into the current copy since it was last current: vanilla redraws them into it this tick (a
		// non-interpolated one that isn't dirty now still shows the frame it was last drawn with, so its blit draw writes the same pixels;
		// interpolated ones draw every tick anyway)
		boolean[] stale = s.stale[spare];
		s.forced = new boolean[stale.length];
		for (int i = 0; i < stale.length; i++) {
			if (stale[i] && !drawn[i]) {
				((AtlasDoubleStateAccess) (Object) states.get(i)).mcopt$adSetDirty(true);
				s.forced[i] = true;
			}
			stale[i] = false;
		}
		((AtlasDoubleAtlasAccess) atlas).mcopt$adSetMipViews(s.mips[spare]);
		s.drawn = drawn;
	}

	/** End of uploadAnimationFrames: the spare (now holding this tick) becomes the atlas; the old copy misses this tick's sprites. */
	public static void after(TextureAtlas atlas) {
		if (takenOver.test(atlas)) return;
		State s = STATES.get(atlas);
		if (s == null || s.drawn == null) return;
		int spare = 1 - s.cur;
		List<SpriteContents.AnimationState> states = ((AtlasDoubleAtlasAccess) atlas).mcopt$adStates();
		for (int i = 0; i < s.forced.length; i++) if (s.forced[i]) ((AtlasDoubleStateAccess) (Object) states.get(i)).mcopt$adSetDirty(false);
		setTexture(atlas, s.resources[spare]);
		boolean[] staleOld = s.stale[s.cur];
		for (int i = 0; i < staleOld.length; i++) staleOld[i] |= s.drawn[i];
		s.cur = spare;
		s.drawn = null;
	}

	/**
	 * Set by a driver that replaces vanilla's animation upload (the own renderer's one-pass animation): true for the uploads it takes over (this
	 * class's hooks on them stand aside; the driver draws into spare(), redrawing staleOfSpare() too, then calls committed()).
	 */
	public static volatile java.util.function.Predicate<TextureAtlas> takenOver = atlas -> false;

	/** The copy nothing in flight samples, or null if atlas isn't double-buffered. */
	public static GpuTexture spare(TextureAtlas atlas) {
		State s = STATES.get(atlas);
		return s == null ? null : s.tex[1 - s.cur];
	}

	/** The sprites (in animation-state order) the spare lacks, or null if atlas isn't double-buffered. */
	public static boolean[] staleOfSpare(TextureAtlas atlas) {
		State s = STATES.get(atlas);
		return s == null ? null : s.stale[1 - s.cur].clone();
	}

	/** The driver has drawn the tick's sprites (drawn: those that changed this tick) and the stale ones into the spare: swap. */
	public static void committed(TextureAtlas atlas, boolean[] drawn) {
		State s = STATES.get(atlas);
		if (s == null) return;
		int spare = 1 - s.cur;
		java.util.Arrays.fill(s.stale[spare], false);
		setTexture(atlas, s.resources[spare]);
		((AtlasDoubleAtlasAccess) atlas).mcopt$adSetMipViews(s.mips[spare]);
		boolean[] staleOld = s.stale[s.cur];
		for (int i = 0; i < staleOld.length && i < drawn.length; i++) staleOld[i] |= drawn[i];
		s.cur = spare;
	}

}
