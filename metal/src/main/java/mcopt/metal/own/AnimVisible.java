package mcopt.metal.own;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;

/**
 * -Dmcopt.own.int.animVisible=true: the blocks atlas animates only the sprites in use, as Sodium's "animate only visible textures"
 * does. A tick's animation draws (TextureAtlas.cycleAnimationFrames: every animated sprite redrawn into the atlas when its frame
 * changes, interpolated ones every tick) leave out the sprites nothing showed since the last tick: not in a section of vanilla's
 * visible list (each compiled mesh records the animated sprites its quads use: solid and cutout by quad, translucent by quad,
 * fluids by their model; FRAPI quads by their UV, through an index of the atlas's animated sprites), and not looked up or drawn by
 * anything else (TextureAtlas.getSprite, AtlasManager.get, BufferBuilder.putBakedQuad / putBlockBakedQuad on the render thread, a
 * particle's sprite). The animations still advance every tick as vanilla's; only the draw is skipped.
 *
 * <p>Not vanilla's picture, in two ways (mcopt.own.int.animVisible=false turns it off): a sprite that comes into use shows the frame it
 * was last drawn with until the next tick, which draws its current frame (Sodium keeps the old frame until the next frame change:
 * seconds for slow animations); and a renderer that takes its sprites another way (a mod's) sees a frozen animation on any tick
 * nothing else showed it. Only the blocks atlas: the others (items, particles, GUI) animate as vanilla. Needs our near terrain with
 * our mesher and the visible list (mcopt.own.mesh, mcopt.own.int.visible); without them nothing is left out. A mesh compiled before
 * the atlas's index existed or against an older one counts as using every sprite.
 *
 * @relies net.minecraft.client.renderer.texture.SpriteContents$AnimationState.tick: a state's frame goes on without being drawn
 * @relies net.minecraft.client.renderer.texture.SpriteContents$AnimationState.needsToDraw: a state's frame goes on without being drawn
 * @relies net.minecraft.client.renderer.texture.SpriteContents$AnimationState.drawToAtlas: a state's frame goes on without being drawn
 */
public final class AnimVisible {
	public static final boolean ON = Boolean.getBoolean("mcopt.own.int.animVisible") && OwnVisible.ON && OwnMesher.ON;
	private static final int GRID = 256;

	/** Mixed into SpriteContents: its bit in the index (-1: none) and the tick number it was last shown at outside the terrain. */
	public interface Sprite {
		int mcopt$animIndex();

		void mcopt$animIndex(int index);

		int mcopt$seen();

		void mcopt$see(int tick);
	}

	/** Mixed into SpriteContents.AnimationState: the sprite it animates (javac keeps no outer reference; set at createAnimationState). */
	public interface State {
		void mcopt$parent(SpriteContents parent);
	}

	/** Mixed into CompiledSectionMesh: the animated sprites its quads use (null: none). */
	public interface MeshMask {
		@Nullable Mask mcopt$animMask();
	}

	/** A mesh's sprites as bits of index; bits null: every sprite (no index when it was compiled). */
	public record Mask(@Nullable Index index, long @Nullable [] bits) {
	}

	/** The blocks atlas's animated sprites (a bit each) and a grid over the atlas's UV square listing the sprites under each cell. */
	public static final class Index {
		final SpriteContents[] sprites;
		final float[] rects;
		final int[][] cells = new int[GRID * GRID][];
		final int words;

		Index(List<TextureAtlasSprite> animated) {
			int n = animated.size();
			this.sprites = new SpriteContents[n];
			this.rects = new float[n * 4];
			this.words = Math.max(1, (n + 63) >> 6);
			for (int i = 0; i < n; i++) {
				TextureAtlasSprite s = animated.get(i);
				this.sprites[i] = s.contents();
				float u0 = Math.min(s.getU0(), s.getU1()), u1 = Math.max(s.getU0(), s.getU1()), v0 = Math.min(s.getV0(), s.getV1()), v1 = Math.max(s.getV0(), s.getV1());
				this.rects[i * 4] = u0;
				this.rects[i * 4 + 1] = v0;
				this.rects[i * 4 + 2] = u1;
				this.rects[i * 4 + 3] = v1;
				int cx0 = cell(u0), cx1 = cell(u1), cy0 = cell(v0), cy1 = cell(v1);
				for (int cy = cy0; cy <= cy1; cy++) {
					for (int cx = cx0; cx <= cx1; cx++) {
						int[] old = this.cells[cy * GRID + cx];
						int[] list = old == null ? new int[1] : java.util.Arrays.copyOf(old, old.length + 1);
						list[list.length - 1] = i;
						this.cells[cy * GRID + cx] = list;
					}
				}
			}
		}

		private static int cell(float t) {
			return Math.max(0, Math.min(GRID - 1, (int) (t * GRID)));
		}

		/** The animated sprite whose rectangle holds (u, v), or -1. */
		int at(float u, float v) {
			int[] list = this.cells[cell(v) * GRID + cell(u)];
			if (list == null) return -1;
			for (int i : list) {
				if (u >= this.rects[i * 4] && v >= this.rects[i * 4 + 1] && u <= this.rects[i * 4 + 2] && v <= this.rects[i * 4 + 3]) return i;
			}
			return -1;
		}
	}

	private static volatile @Nullable Index index;
	/** Sections whose current mesh uses animated sprites, with them (any thread writes: RenderSection.setSectionMesh / reset). */
	private static final Map<SectionRenderDispatcher.RenderSection, Mask> SECTIONS = new ConcurrentHashMap<>();
	/** Changes of SECTIONS, each counted after it is made. */
	private static final java.util.concurrent.atomic.AtomicInteger CHANGES = new java.util.concurrent.atomic.AtomicInteger();
	/** Render thread: SECTIONS as arrays (RenderSection.index, mask), made when it has changed: the walk of each tick then only touches the
	 * sections seen since the last one, not every section's object. */
	private static int[] flatIndex = new int[0];
	private static Mask[] flatMask = new Mask[0];
	private static int flatCount, flatChanges = -1;
	/** Render thread: the blocks atlas's animation ticks so far; what's shown is stamped with it (shown since the last tick: stamp == tick). */
	static int tick;
	/** Render thread, inside the blocks atlas's cycleAnimationFrames: this tick's verdict. */
	public static boolean managing;
	private static boolean allActive;
	private static long[] active = new long[1];

	private AnimVisible() {
	}

	public static @Nullable Index index() {
		return index;
	}

	/** Render thread: the blocks atlas (re)uploaded its sprites: a new index, every animated sprite's bit set on its contents. */
	public static void atlasUploaded(List<TextureAtlasSprite> sprites) {
		List<TextureAtlasSprite> animated = new java.util.ArrayList<>();
		for (TextureAtlasSprite s : sprites) {
			((Sprite) s.contents()).mcopt$animIndex(-1);
			if (s.contents().isAnimated()) animated.add(s);
		}
		Index x = new Index(animated);
		for (int i = 0; i < x.sprites.length; i++) ((Sprite) x.sprites[i]).mcopt$animIndex(i);
		index = x;
		if (mcopt.metal.Log.ON) System.out.println("mcopt-own animVisible: " + animated.size() + " animated sprites in the blocks atlas");
	}

	// ---- per compile (a meshing worker, through OwnQuads) ----

	/** Sets sprite's bit in bits (index x), or returns false if its contents aren't x's (the caller then counts every sprite). */
	static boolean note(long[] bits, Index x, TextureAtlasSprite sprite) {
		SpriteContents c = sprite.contents();
		if (!c.isAnimated()) return true;
		int i = ((Sprite) c).mcopt$animIndex();
		if (i < 0 || i >= x.sprites.length || x.sprites[i] != c) return false;
		bits[i >> 6] |= 1L << i;
		return true;
	}

	/** Sets the bit of the animated sprite under the quad's UV centre (uv: four vertices' u, v), if any. */
	static void noteUv(long[] bits, Index x, float[] uv) {
		int i = x.at((uv[0] + uv[2] + uv[4] + uv[6]) * 0.25F, (uv[1] + uv[3] + uv[5] + uv[7]) * 0.25F);
		if (i >= 0) bits[i >> 6] |= 1L << i;
	}

	/** A fluid model's sprites (still, flowing, overlay); false as note. */
	static boolean noteFluid(long[] bits, Index x, FluidModel model) {
		boolean ok = note(bits, x, model.stillMaterial().sprite()) & note(bits, x, model.flowingMaterial().sprite());
		if (model.overlayMaterial() != null) ok &= note(bits, x, model.overlayMaterial().sprite());
		return ok;
	}

	// ---- per section (any thread) ----

	/** A section's mesh became mesh (null: none). */
	public static void meshSet(SectionRenderDispatcher.RenderSection section, @Nullable Object mesh) {
		Mask m = mesh instanceof MeshMask h ? h.mcopt$animMask() : null;
		if (m == null) SECTIONS.remove(section);
		else SECTIONS.put(section, m);
		CHANGES.incrementAndGet();
	}

	// ---- outside the terrain (render thread) ----

	/** sprite was looked up or drawn now. */
	public static void shown(@Nullable TextureAtlasSprite sprite) {
		if (sprite == null) return;
		SpriteContents c = sprite.contents();
		if (((Sprite) c).mcopt$animIndex() >= 0 && RenderSystem.isOnRenderThread()) ((Sprite) c).mcopt$see(tick);
	}

	// ---- per tick (render thread) ----

	/** The blocks atlas's cycleAnimationFrames begins: which sprites were shown since the last tick. */
	public static void tickBegins() {
		Index x = index;
		int words = x == null ? 1 : x.words;
		if (active.length != words) active = new long[words];
		else java.util.Arrays.fill(active, 0);
		boolean all = x == null;
		if (!all) flatten();
		for (int i = 0; i < flatCount && !all; i++) {
			if (!OwnVisible.seenSince(flatIndex[i], tick)) continue;
			Mask m = flatMask[i];
			if (m.index() != x || m.bits() == null) {
				all = true;
				break;
			}
			long[] b = m.bits();
			for (int w = 0; w < words; w++) active[w] |= b[w];
		}
		allActive = all;
		managing = true;
	}

	private static void flatten() {
		int changes = CHANGES.get();
		if (changes == flatChanges) return;
		int n = 0, old = flatCount;
		for (Map.Entry<SectionRenderDispatcher.RenderSection, Mask> e : SECTIONS.entrySet()) {
			if (n == flatIndex.length) {
				flatIndex = java.util.Arrays.copyOf(flatIndex, Math.max(1024, n * 2));
				flatMask = java.util.Arrays.copyOf(flatMask, flatIndex.length);
			}
			flatIndex[n] = e.getKey().index;
			flatMask[n++] = e.getValue();
		}
		if (n < old) java.util.Arrays.fill(flatMask, n, old, null);
		flatCount = n;
		flatChanges = changes;
	}

	/** cycleAnimationFrames ended: what's shown from now on counts for the next tick. */
	public static void tickEnds() {
		managing = false;
		OwnVisible.animTick(++tick);
	}

	/** Whether contents (one of this tick's animated sprites) was shown since the last tick. */
	public static boolean active(SpriteContents contents) {
		if (allActive) return true;
		Sprite s = (Sprite) contents;
		int i = s.mcopt$animIndex();
		Index x = index;
		if (i < 0 || x == null || i >= x.sprites.length || x.sprites[i] != contents) return true;  // (not in the index: as vanilla)
		return (active[i >> 6] & 1L << i) != 0 || s.mcopt$seen() >= tick;
	}

}
