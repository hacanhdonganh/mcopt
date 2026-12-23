package mcopt.metal.cpu;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;

/**
 * -Dmcopt.cpu.animAll=true: Sodium's "animate only visible textures" in every atlas (its features.textures.animations.tracking and
 * textures.scan), for the atlases mcopt's AnimVisible doesn't manage: all but the blocks one (items, particles, GUI, signs, banners,
 * shields, decorated pots, trims...). A tick's animation draws (TextureAtlas.cycleAnimationFrames) leave out the sprites nothing looked up
 * or drew on the render thread since the last tick: TextureAtlas.getSprite, AtlasManager.get, a sprite wrapping a consumer
 * (TextureAtlasSprite as UvMapping: model parts drawn with a material), GuiGraphicsExtractor.blitSprite with a sprite, a sprite glyph in
 * text, a particle's sprite, BufferBuilder.putBakedQuad (items). The animations still advance every tick as vanilla's; only the draw is
 * skipped, and a sprite shown again draws its current frame at the next tick. A sprite whose animation state isn't vanilla's own class (a
 * mod's) animates as vanilla (Sodium's scan).
 *
 * <p>Not vanilla's picture (switchable on the video screen, with AnimVisible, as Sodium's option): a sprite that comes back into use shows
 * the frame it was last drawn with until the next tick (at most 50 ms); a mod that keeps a sprite and draws it some other way sees it
 * frozen. The blocks atlas: AnimVisible's (with mcopt's terrain), else vanilla's.
 */
public final class AnimAll {
	public static final boolean ON = Boolean.getBoolean("mcopt.cpu.animAll");

	/** Mixed into SpriteContents: the textures tick it was last shown in. */
	public interface Sprite {
		int mcopt$shownAt();

		void mcopt$shownAt(int tick);
	}

	/** Mixed into SpriteContents.AnimationState: the sprite it animates, when that state is vanilla's own (else null: unmanaged). */
	public interface State {
		void mcopt$allParent(SpriteContents parent);
	}

	/** Render thread: TextureManager ticks so far; what's shown between two ticks is stamped with the earlier one's count. */
	private static int tick;
	/** Render thread, inside the cycleAnimationFrames of an atlas this manages. */
	public static boolean managing;

	private AnimAll() {
	}

	/** sprite was looked up or drawn now. */
	public static void shown(@Nullable TextureAtlasSprite sprite) {
		if (sprite != null && RenderSystem.isOnRenderThread()) ((Sprite) sprite.contents()).mcopt$shownAt(tick);
	}

	/** TextureManager.tick begins: the atlases' animation ticks follow. */
	public static void texturesTick() {
		tick++;
	}

	/** Whether contents was shown since the last textures tick. */
	public static boolean active(SpriteContents contents) {
		return ((Sprite) contents).mcopt$shownAt() >= tick - 1;
	}
}
