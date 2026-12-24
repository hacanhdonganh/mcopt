package mcopt.metal.ui;

import com.google.common.collect.ImmutableList;
import com.mojang.blaze3d.platform.MacosUtil;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import mcopt.metal.Profile;
import mcopt.metal.mixin.ui.OptionInstanceAccess;
import mcopt.metal.mixin.ui.TooltipAccess;
import mcopt.metal.mixin.ui.WidgetTooltipAccess;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.ResettableOptionWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.UnsupportedGraphicsWarningScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.GpuWarnlistManager;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * mcopt's video settings, in place of vanilla's (VideoScreenMixin): pages on the left, the page's options in the middle, the
 * hovered option's description on the right. Vanilla's options are vanilla's own widgets, so they behave and save exactly as
 * on vanilla's screen; the mcopt pages edit config/mcopt.properties (McoptConfig), which applies after a restart. An
 * OptionsSubScreen, so graphics presets refresh its buttons as they do vanilla's. "Vanilla screen" opens vanilla's.
 */
public final class VideoScreen extends OptionsSubScreen {
	// Sodium's layout (its Layout class): rows 18 high, a 125 wide page list, a 210 wide option list with a 7 wide scrollbar 5 away,
	// a 20 high search bar on top, 65 x 20 buttons, 3 between groups and 6 between pages, labels 6 in from a row's edge
	private static final int ROW = 18, PAGE_HEADER = 27, PAGE_LIST_W = 125, LIST_W = 222, TOP_BAR = 20, BUTTON_W = 65, BUTTON_H = 20;
	/** LIST_GAP: Sodium's headers and options start this far right of the page list (their right edge stays). */
	private static final int GROUP_GAP = 3, PAGE_GAP = 6, INSET = 3, TEXT_PAD = 6, LIST_GAP = 3;
	private static final int WHITE = Flat.TEXT, YELLOW = 0xFFFFE070, RED = 0xFFFF6060;
	/** Set while "Vanilla screen" opens vanilla's (VideoScreenMixin then lets it through once). */
	private static boolean vanillaPass;
	/** Where the list was scrolled, kept over a rebuild (resize, the transparency warning) and the next opening. */
	private static double lastScroll;

	private final GpuWarnlistManager gpuWarnlistManager;
	private final int oldMipmaps, oldAnisotropyBit;
	private final TextureFilteringMethod oldTextureFiltering;
	private final List<Page> pages = new ArrayList<>();
	/** The current page's widgets by their option, for refreshes (graphics preset, fullscreen key) and the anisotropy slider. */
	private final Map<OptionInstance<?>, AbstractWidget> widgets = new IdentityHashMap<>();
	private @Nullable Monitor fullscreenModeMonitor;
	private @Nullable OptionList rows;
	/** The content box (Sodium's: up to 555 wide and centred on a wide screen, 6 off top and bottom on a tall one), and the parts. */
	private int boxX, boxY, boxW, boxH, listX, listY, listH, tipX, tipY, tipW, tipH;
	private boolean insetX, insetY;
	/** The search bar's text: the list shows only options whose name has it. */
	private String query = "";
	private net.minecraft.client.gui.components.@Nullable EditBox search;
	/** mcopt's settings in the file differ from what runs (checked on init and on each change, not every frame: it reads the file). */
	private boolean restart;
	/**
	 * Apply / Undo: each vanilla option on the screen edits a pending copy (same values, name, tooltip; no effect when set), and
	 * mcopt's settings wait here (key to value, empty: commented out). Apply sets the real options and writes the config; Undo
	 * drops them. Kept over a rebuild, so a resize doesn't lose them.
	 */
	private final Map<OptionInstance<?>, OptionInstance<?>> pending = new java.util.LinkedHashMap<>();
	private final Map<String, Optional<String>> pendingConfig = new java.util.LinkedHashMap<>();
	/** Each copied option's value when its copy was made: Apply sets only what the player changed (a preset may have moved the rest). */
	private final Map<OptionInstance<?>, Object> base = new IdentityHashMap<>();
	/** Set while Apply sets the real options: a graphics preset's resetOption calls then leave the copies alone. */
	private boolean applying;
	private @Nullable OptionInstance<Integer> fullscreenModeOption, fullscreenModeChoice;
	private @Nullable Button applyButton, undoButton, doneButton;
	private boolean lastFullscreen;

	public VideoScreen(Screen lastScreen) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("options.videoTitle"));
		this.gpuWarnlistManager = this.minecraft.getGpuWarnlistManager();
		this.gpuWarnlistManager.resetWarnings();
		this.oldMipmaps = this.options.mipmapLevels().get();
		this.oldAnisotropyBit = this.options.maxAnisotropyBit().get();
		this.oldTextureFiltering = this.options.textureFiltering().get();
		this.lastFullscreen = this.options.fullscreen().get();
		this.pages.add(new Page(text("page.general", "General"), this::general));
		this.pages.add(new Page(text("page.quality", "Quality"), this::quality));
		this.pages.add(new Page(text("page.performance", "Performance"), this::performance));
		this.pages.add(new Page(text("page.mcopt", "Renderer"), this::mcopt));
	}

	/** True once after "Vanilla screen" asked for vanilla's screen: VideoScreenMixin then lets it open. */
	public static boolean takeVanillaPass() {
		boolean pass = vanillaPass;
		vanillaPass = false;
		return pass;
	}

	static Component text(String key, String english) {
		return Component.translatableWithFallback("mcopt.video." + key, english);
	}

	// ---- pages ----

	// The pages and their groups follow Sodium's video settings (General, Quality, Performance), so the screen reads as Sodium's
	// does; options Sodium leaves out (graphics preset, view bobbing, menu blur) stay on vanilla's screen. mcopt's own settings
	// get a section of their own in the sidebar, as another mod's would in Sodium.

	private void general(OptionList list) {
		list.option(this.options.renderDistance(), "renderDistance", "How far away chunks are drawn. The biggest cost on the GPU: every step out adds a ring of chunks to draw. On a server, the server's own view distance can be lower.");
		list.option(this.options.simulationDistance(), "simulationDistance", "How far from you the world ticks (mobs move, crops grow). In singleplayer it costs CPU; on a server the server decides.");
		list.option(this.options.gamma(), "gamma", "Brightness of dark areas. Costs nothing.");
		list.gap();
		list.option(this.options.guiScale(), "guiScale", "Size of menus and the HUD. Costs nothing.");
		if (this.fullscreenModeChoice == null) this.fullscreenModeChoice = this.fullscreenChoice();
		list.option(this.fullscreenModeChoice, "fullscreenMode", "Off: a window. Borderless: the window fills the screen. Exclusive: the game takes over the display, at the resolution below. F11 switches fullscreen too.");
		if (this.fullscreenModeOption == null) this.fullscreenModeOption = this.fullscreenMode();
		list.option(this.fullscreenModeOption);
		list.option(this.options.enableVsync(), "enableVsync", "Waits for the display before showing each frame: no tearing, but fps stops at the display's refresh rate (120 on a ProMotion MacBook). Off for the most fps.");
		list.option(this.options.framerateLimit(), "framerateLimit", "The most frames per second the game draws. Unlimited for the most fps; a cap saves battery and heat.");
		list.gap();
		list.option(this.options.attackIndicator(), "attackIndicator", "Where the attack cooldown shows: under the crosshair, on the hotbar, or not at all.");
		list.option(this.options.showAutosaveIndicator(), "showAutosaveIndicator", "An icon in the corner while the world saves (singleplayer).");
		list.gap();
		list.option(this.options.preferredGraphicsBackend());
		if (MacosUtil.IS_MACOS) list.option(this.options.macFullscreenMenuVisibility());
	}

	private void quality(OptionList list) {
		list.option(this.options.improvedTransparency());
		list.gap();
		list.option(this.options.cloudStatus(), "cloudStatus", "Fancy clouds have depth, Fast clouds are flat, Off draws none. Small GPU cost.");
		list.option(this.options.cloudRange(), "cloudRange", "How far away clouds are drawn.");
		list.option(this.options.weatherRadius());
		list.option(this.options.cutoutLeaves());
		list.option(this.options.particles(), "particles", "How many particles (smoke, rain splashes, block breaking) are shown. Fewer helps in busy scenes.");
		list.option(this.options.ambientOcclusion(), "ambientOcclusion", "Smooth lighting: soft shadows in corners and under blocks. Makes chunk building a little slower; drawing costs about the same.");
		list.option(this.options.biomeBlendRadius(), "biomeBlendRadius", "How smoothly grass, leaf and water colours fade between biomes. Larger makes chunk building slower (not drawing). Off shows hard edges at biome borders.");
		list.option(this.options.entityDistanceScaling(), "entityDistanceScaling", "How far away mobs, items and other entities are drawn, as a percent of the usual distance. Lower helps where there are many entities.");
		list.option(this.options.entityShadows(), "entityShadows", "The round shadow under mobs and items.");
		list.option(this.options.vignette());
		list.option(this.options.chunkSectionFadeInTime());
		list.gap();
		list.option(this.options.mipmapLevels(), "mipmapLevels", "Smaller copies of textures for far-away blocks, so they don't shimmer. 4 looks best; it costs very little.");
		list.gap();
		list.option(this.options.textureFiltering());
		list.option(this.options.maxAnisotropyBit());
	}

	private void performance(OptionList list) {
		list.option(this.options.prioritizeChunkUpdates());
		list.gap();
		list.option(this.options.inactivityFpsLimit());
	}

	/** mcopt's own settings: written to config/mcopt.properties at Apply, used from the next start. */
	private void mcopt(OptionList list) {
		String profile = this.shown("profile", Profile.name());
		list.restart(CycleButton.<String>builder(VideoScreen::profileName, profile)
			.withValues(List.of("indie", "alpha", "none"))
			.withTooltip(v -> Tooltip.create(profileInfo(v)))
			.create(text("profile", "Renderer"), (b, v) -> this.save("profile", v)), text("profile", "Renderer"));
		boolean metal = Boolean.parseBoolean(this.shown("mcopt.metal", "true"));
		list.restart(CycleButton.onOffBuilder(metal)
			.withTooltip(v -> Tooltip.create(text("metal.info", "Draws the game with Apple Metal. mcopt's own renderer needs it; off, the game"
				+ " uses its usual graphics backend and mcopt's renderer stays off.")))
			.create(text("metal", "Metal backend"), (b, v) -> this.save("mcopt.metal", v ? null : "false")), text("metal", "Metal backend"));
		list.gap();
		boolean entityCull = Boolean.parseBoolean(this.shown("mcopt.own.int.entityCull", profileDefault(profile, "mcopt.own.int.entityCull")));
		list.restart(CycleButton.onOffBuilder(entityCull)
			.withTooltip(v -> Tooltip.create(text("entityCull.info", "Mobs and other entities hidden behind terrain aren't drawn."
				+ " Glowing, named and ridden entities are always drawn. Needs the mcopt (Metal) renderer.")))
			.create(text("entityCull", "Entity culling"), (b, v) -> this.saveFlag(profile, "mcopt.own.int.entityCull", v)), text("entityCull", "Entity culling"));
		boolean fogOcclusion = Boolean.parseBoolean(this.shown("mcopt.cpu.fogOcclusion", profileDefault(profile, "mcopt.cpu.fogOcclusion")));
		list.restart(CycleButton.onOffBuilder(fogOcclusion)
			.withTooltip(v -> Tooltip.create(text("fogOcclusion.info", "Terrain wholly hidden in fog (under water, in lava or"
				+ " powder snow, with Blindness or Darkness) isn't drawn or rebuilt. The picture is the same.")))
			.create(text("fogOcclusion", "Fog occlusion"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.fogOcclusion", v)), text("fogOcclusion", "Fog occlusion"));
		boolean sphereFog = Boolean.parseBoolean(this.shown("mcopt.own.sphereFog", profileDefault(profile, "mcopt.own.sphereFog")));
		list.restart(CycleButton.onOffBuilder(sphereFog)
			.withTooltip(v -> Tooltip.create(text("sphereFog.info", "The fog at the edge of the render distance is a sphere around you, not a"
				+ " cylinder, and terrain past it isn't drawn or built. Faster with high mountains or when flying high; the edge of the world looks"
				+ " different there. Needs the mcopt (Metal) renderer.")))
			.create(text("sphereFog", "Spherical fog"), (b, v) -> this.saveFlag(profile, "mcopt.own.sphereFog", v)), text("sphereFog", "Spherical fog"));
		boolean blockEntityCull = Boolean.parseBoolean(this.shown("mcopt.cpu.blockEntityCull", profileDefault(profile, "mcopt.cpu.blockEntityCull")));
		list.restart(CycleButton.onOffBuilder(blockEntityCull)
			.withTooltip(v -> Tooltip.create(text("blockEntityCull.info", "Chests, signs, banners and other block entities outside the"
				+ " screen aren't prepared or drawn. A mod's block entity that draws far outside its block could vanish at the screen's edge.")))
			.create(text("blockEntityCull", "Block entity culling"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.blockEntityCull", v)), text("blockEntityCull", "Block entity culling"));
		boolean tPlanes = Boolean.parseBoolean(this.shown("mcopt.own.mesh.tPlanes", profileDefault(profile, "mcopt.own.mesh.tPlanes")))
			|| Boolean.parseBoolean(this.shown("mcopt.own.mesh.tTopo", profileDefault(profile, "mcopt.own.mesh.tTopo")));
		list.restart(CycleButton.onOffBuilder(tPlanes)
			.withTooltip(v -> Tooltip.create(text("tPlanes.info", "See-through faces (water, glass, ice) are drawn in an order that is right wherever"
				+ " one can cover another, not just by the distance of their centres, and nearby ones are sorted again only when you cross the plane"
				+ " of one of their faces. Needs the mcopt (Metal) renderer.")))
			.create(text("tPlanes", "Translucency sorting"), (b, v) -> {
				this.saveFlag(profile, "mcopt.own.mesh.tPlanes", v);
				this.saveFlag(profile, "mcopt.own.mesh.tTopo", v);
			}), text("tPlanes", "Translucency sorting"));
		boolean tSplit = Boolean.parseBoolean(this.shown("mcopt.own.mesh.tSplit", profileDefault(profile, "mcopt.own.mesh.tSplit")));
		list.restart(CycleButton.onOffBuilder(tSplit)
			.withTooltip(v -> Tooltip.create(text("tSplit.info", "See-through faces that cut through each other, as a waterlogged glass pane through the"
				+ " water's surface, are split where they cross so they can be drawn in the right order. Adds at most as many faces as such a chunk"
				+ " had. Needs Translucency sorting and the mcopt (Metal) renderer.")))
			.create(text("tSplit", "Block transparency limits"), (b, v) -> this.saveFlag(profile, "mcopt.own.mesh.tSplit", v)), text("tSplit", "Block transparency limits"));
		boolean fluidSmooth = Boolean.parseBoolean(this.shown("mcopt.cpu.fluidSmooth", profileDefault(profile, "mcopt.cpu.fluidSmooth")));
		list.restart(CycleButton.onOffBuilder(fluidSmooth)
			.withTooltip(v -> Tooltip.create(text("fluidSmooth.info", "With Smooth Lighting on, water and lava are lit smoothly across their"
				+ " surface instead of in block-sized steps.")))
			.create(text("fluidSmooth", "Smooth fluid lighting"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.fluidSmooth", v)), text("fluidSmooth", "Smooth fluid lighting"));
		boolean fluidCull = Boolean.parseBoolean(this.shown("mcopt.cpu.fluidCull", profileDefault(profile, "mcopt.cpu.fluidCull")));
		list.restart(CycleButton.onOffBuilder(fluidCull)
			.withTooltip(v -> Tooltip.create(text("fluidCull.info", "Water and lava surfaces sealed under solid blocks, as in flooded"
				+ " caves and ocean monuments, aren't drawn. Faster underwater; at a very shallow angle a gap can rarely show at the edge of such a surface.")))
			.create(text("fluidCull", "Fluid culling"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.fluidCull", v)), text("fluidCull", "Fluid culling"));
		if (mcopt.metal.cpu.MinimapReuse.XAERO) {
			boolean minimap = Boolean.parseBoolean(this.shown("mcopt.cpu.minimapReuse", profileDefault(profile, "mcopt.cpu.minimapReuse")));
			list.restart(CycleButton.onOffBuilder(minimap)
				.withTooltip(v -> Tooltip.create(text("minimapReuse.info", "Above 250 fps, Xaero's minimap isn't drawn again for every frame but"
					+ " every 4 milliseconds. Faster; the map can be that much behind the world.")))
				.create(text("minimapReuse", "Lighter minimap"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.minimapReuse", v)), text("minimapReuse", "Lighter minimap"));
		}
		boolean fluidShape = Boolean.parseBoolean(this.shown("mcopt.cpu.fluidShape", profileDefault(profile, "mcopt.cpu.fluidShape")));
		list.restart(CycleButton.onOffBuilder(fluidShape)
			.withTooltip(v -> Tooltip.create(text("fluidShape.info", "A water surface next to waterlogged stairs, slabs or walls"
				+ " only bends towards water it actually touches, so it looks more even there. In some spots it won't slant with the flow. Looks only.")))
			.create(text("fluidShape", "Fluid shaping"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.fluidShape", v)), text("fluidShape", "Fluid shaping"));
		boolean vignette = !Boolean.parseBoolean(this.shown("mcopt.cpu.noVignette", "false"));
		list.restart(CycleButton.onOffBuilder(vignette)
			.withTooltip(v -> Tooltip.create(text("vignette.info", "Off, the darkened edges of the screen aren't drawn.")))
			.create(text("vignette", "Vignette"), (b, v) -> this.save("mcopt.cpu.noVignette", v ? null : "true")), text("vignette", "Vignette"));
		boolean entitySort = Boolean.parseBoolean(this.shown("mcopt.cpu.entitySort", profileDefault(profile, "mcopt.cpu.entitySort")));
		list.restart(CycleButton.onOffBuilder(entitySort)
			.withTooltip(v -> Tooltip.create(text("entitySort.info", "See-through parts of mobs, items and particles are sorted by their"
				+ " nearest corner, so fewer of them draw over parts in front.")))
			.create(text("entitySort", "Entity sorting"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.entitySort", v)), text("entitySort", "Entity sorting"));
		boolean leafCore = Boolean.parseBoolean(this.shown("mcopt.own.mesh.leafCore", profileDefault(profile, "mcopt.own.mesh.leafCore")));
		list.restart(CycleButton.onOffBuilder(leafCore)
			.withTooltip(v -> Tooltip.create(text("leafCore.info", "With see-through leaves on, leaves buried on all sides by other leaves"
				+ " are drawn as one solid core. Faster near trees; treetops let slightly less light through their holes.")))
			.create(text("leafCore", "Leaf culling"), (b, v) -> this.saveFlag(profile, "mcopt.own.mesh.leafCore", v)), text("leafCore", "Leaf culling"));
		String holdDefault = profileDefault(profile, "mcopt.own.frag.uoccHoldUs");
		boolean holdOn = holdDefault.equals("4000"), hold = this.shown("mcopt.own.frag.uoccHoldUs", holdDefault).matches("[1-9]\\d*");
		list.restart(CycleButton.onOffBuilder(hold)
			.withTooltip(v -> Tooltip.create(text("occlusionHold.info", "What the terrain hides is worked out every 4 milliseconds instead of"
				+ " in every frame. Faster while moving and turning; a few pixels can appear one or two frames late.")))
			.create(text("occlusionHold", "Reuse occlusion"), (b, v) -> this.save("mcopt.own.frag.uoccHoldUs",
				v == holdOn ? null : v ? "4000" : "0")), text("occlusionHold", "Reuse occlusion"));
		boolean rawMouse = Boolean.parseBoolean(this.shown("mcopt.mouse.raw", profileDefault(profile, "mcopt.mouse.raw")));
		list.restart(CycleButton.onOffBuilder(rawMouse)
			.withTooltip(v -> Tooltip.create(text("rawMouse.info", "The camera follows the mouse's own reports instead of a macOS event for"
				+ " each. Turning stays fast with mice that report 1000 to 8000 times a second. Pointer acceleration no longer applies.")))
			.create(text("rawMouse", "Raw mouse input"), (b, v) -> this.saveFlag(profile, "mcopt.mouse.raw", v)), text("rawMouse", "Raw mouse input"));
		boolean itemSides = Boolean.parseBoolean(this.shown("mcopt.cpu.itemSides", profileDefault(profile, "mcopt.cpu.itemSides")));
		list.restart(CycleButton.onOffBuilder(itemSides)
			.withTooltip(v -> Tooltip.create(text("itemSides.info", "The edges of flat items are built from far fewer pieces. They look the"
				+ " same but for tiny shifts inside a run of edge pixels.")))
			.create(text("itemSides", "Lighter item models"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.itemSides", v)), text("itemSides", "Lighter item models"));
		boolean animVisible = Boolean.parseBoolean(this.shown("mcopt.cpu.animAll", profileDefault(profile, "mcopt.cpu.animAll")))
			|| Boolean.parseBoolean(this.shown("mcopt.own.int.animVisible", profileDefault(profile, "mcopt.own.int.animVisible")));
		list.restart(CycleButton.onOffBuilder(animVisible)
			.withTooltip(v -> Tooltip.create(text("animVisible.info", "Animated textures (water, lava, fire, portals, animated items, GUI and"
				+ " particle sprites) are only updated while something on screen uses them. One that comes back into view can show an old frame for"
				+ " a moment. The blocks part needs the mcopt (Metal) renderer.")))
			.create(text("animVisible", "Animate only visible textures"), (b, v) -> {
				this.saveFlag(profile, "mcopt.cpu.animAll", v);
				this.saveFlag(profile, "mcopt.own.int.animVisible", v);
			}), text("animVisible", "Animate only visible textures"));
		boolean cube = Boolean.parseBoolean(this.shown("mcopt.cpu.cube", profileDefault(profile, "mcopt.cpu.cube")));
		list.restart(CycleButton.onOffBuilder(cube)
			.withTooltip(v -> Tooltip.create(text("cube.info", "Draws entity models faster: each corner of a model box is computed once"
				+ " instead of once per face. The picture is exactly the same.")))
			.create(text("cube", "Fast entity models"), (b, v) -> this.saveFlag(profile, "mcopt.cpu.cube", v)), text("cube", "Fast entity models"));
		list.info(this.status());
	}

	/** Fullscreen as one option, as Sodium has it: off, borderless (fullscreen, not exclusive) or exclusive. */
	private OptionInstance<Integer> fullscreenChoice() {
		return new OptionInstance<>("mcopt.video.fullscreenMode", OptionInstance.noTooltip(),
			// (the value alone: a cycle button puts the name in front itself)
			(caption, v) -> v == 0 ? CommonComponents.OPTION_OFF : v == 1 ? text("fullscreenMode.borderless", "Borderless") : text("fullscreenMode.exclusive", "Exclusive"),
			new OptionInstance.Enum<>(List.of(0, 1, 2), com.mojang.serialization.Codec.INT), this.currentFullscreen(), v -> {
				this.options.exclusiveFullscreen().set(v == 2);
				this.options.fullscreen().set(v != 0);
			});
	}

	private int currentFullscreen() {
		return !this.options.fullscreen().get() ? 0 : this.options.exclusiveFullscreen().get() ? 2 : 1;
	}

	/** Holds key's new value (null: commented out) for Apply; the file keeps its value until then. */
	private void save(String key, @Nullable String value) {
		this.pendingConfig.put(key, Optional.ofNullable(value));
	}

	/** An on/off switch: kept out of the file (commented out) when it equals what profile sets, so the profile goes on deciding. */
	private void saveFlag(String profile, String key, boolean on) {
		this.save(key, Boolean.toString(on).equals(profileDefault(profile, key)) ? null : Boolean.toString(on));
	}

	/** What profile sets key to, "false" when it doesn't set it. */
	private static String profileDefault(String profile, String key) {
		java.util.Properties p = new java.util.Properties();
		if (!profile.equals("none")) {
			try (java.io.InputStream in = Profile.class.getResourceAsStream("/mcopt/profiles/" + profile + ".properties")) {
				if (in != null) p.load(in);
			} catch (java.io.IOException e) {
				// (as without the key)
			}
		}
		return p.getProperty(key, "false").trim();
	}

	/** What the screen shows for key: the held value, else the file's, else fallback (what Profile applies then). */
	private String shown(String key, String fallback) {
		Optional<String> held = this.pendingConfig.get(key);
		if (held != null) return held.orElse(fallback);
		return configOr(key, fallback);
	}

	/** The option's pending copy (made on first use): what the screen's widget edits until Apply. */
	@SuppressWarnings("unchecked")
	private <T> OptionInstance<T> pendingCopy(OptionInstance<T> option) {
		return (OptionInstance<T>) this.pending.computeIfAbsent(option, o -> {
			this.base.put(option, option.get());
			OptionInstanceAccess access = (OptionInstanceAccess) (Object) option;
			Component caption = access.mcopt$caption();
			String key = caption.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t ? t.getKey() : caption.getString();
			java.util.function.Function<T, Component> toString = (java.util.function.Function<T, Component>) access.mcopt$toString();
			return new OptionInstance<>(key, (OptionInstance.TooltipSupplier<T>) access.mcopt$tooltip(), (c, v) -> toString.apply(v), option.values(),
				option.codec(), option.get(), v -> { });
		});
	}

	private boolean dirty() {
		if (!this.pendingConfig.isEmpty()) return true;
		for (Map.Entry<OptionInstance<?>, OptionInstance<?>> e : this.pending.entrySet()) {
			if (!java.util.Objects.equals(e.getKey().get(), e.getValue().get())) return true;
		}
		return false;
	}

	/** Sets the real options to the pending values (a graphics preset first, so options changed with it win) and writes the config. */
	private void apply() {
		this.applyUnsavedChanges();
		this.applying = true;
		try {
			OptionInstance<?> preset = this.options.graphicsPreset();
			if (this.pending.containsKey(preset)) commit(preset, this.pending.get(preset));
			for (Map.Entry<OptionInstance<?>, OptionInstance<?>> e : this.pending.entrySet()) {
				if (e.getKey() != preset && !java.util.Objects.equals(e.getValue().get(), this.base.get(e.getKey()))) commit(e.getKey(), e.getValue());
			}
		} finally {
			this.applying = false;
		}
		this.pendingConfig.forEach((key, value) -> McoptConfig.set(key, value.orElse(null)));
		this.options.save();
		this.pending.clear();
		this.base.clear();
		this.pendingConfig.clear();
		this.rebuildWidgets();
	}

	@SuppressWarnings("unchecked")
	private static <T> void commit(OptionInstance<T> option, OptionInstance<?> copy) {
		T value = (T) copy.get();
		if (java.util.Objects.equals(value, option.get())) return;
		option.set(value);
	}

	/** Drops every change not applied yet. */
	private void undo() {
		this.pending.clear();
		this.base.clear();
		this.pendingConfig.clear();
		this.rebuildWidgets();
	}

	/** The config file's value, else fallback (what Profile applies when the file doesn't set it). */
	private static String configOr(String key, String fallback) {
		String v = McoptConfig.get(key);
		return v == null ? fallback : v;
	}

	private static Component profileName(String profile) {
		return switch (profile) {
			case "indie" -> text("profile.indie", "mcopt (Metal)");
			case "alpha" -> text("profile.alpha", "Vanilla + tweaks");
			case "none" -> text("profile.none", "Vanilla");
			default -> Component.literal(profile);
		};
	}

	private static Component profileInfo(String profile) {
		return switch (profile) {
			case "indie" -> text("profile.indie.info", "mcopt's own terrain renderer on Apple Metal, the fastest.");
			case "alpha" -> text("profile.alpha.info", "Minecraft's own renderer with mcopt's measured tweaks (startup, frame pacing).");
			case "none" -> text("profile.none.info", "Minecraft's own renderer with none of mcopt's optimizations; only the Metal backend.");
			default -> Component.literal(profile);
		};
	}

	/** What runs now, and what a restart would change. */
	private Component status() {
		boolean own = Boolean.getBoolean("mcopt.own") && Boolean.parseBoolean(System.getProperty("mcopt.metal", "true"))
			&& !net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		int cores = Profile.gpuCores();
		return text("status", "Now: %s. GPU cores: %s.", own ? text("status.own", "mcopt's renderer") : text("status.vanilla", "Minecraft's renderer"),
			cores < 0 ? "?" : Integer.toString(cores));
	}

	static Component text(String key, String english, Object... args) {
		return Component.translatableWithFallback("mcopt.video." + key, english, args);
	}

	/** Vanilla's fullscreen resolution option (VideoSettingsScreen.addOptions), for this screen's monitor. */
	private OptionInstance<Integer> fullscreenMode() {
		Window window = this.minecraft.getWindow();
		this.fullscreenModeMonitor = window.findBestMonitor();
		Monitor monitor = this.fullscreenModeMonitor;
		int initial = monitor == null ? -1 : window.getPreferredFullscreenVideoMode().map(monitor::indexOfMode).orElse(-1);
		return new OptionInstance<>(
			"options.fullscreen.exclusive.mode",
			OptionInstance.cachedConstantTooltip(Component.translatable("options.fullscreen.exclusive.mode.tooltip")),
			(caption, value) -> {
				if (monitor == null) return Component.translatable("options.fullscreen.unavailable");
				if (value == -1) return Options.genericValueLabel(caption, Component.translatable("options.fullscreen.current"));
				VideoMode mode = monitor.mode(value);
				return Options.genericValueLabel(caption, Component.translatable("options.fullscreen.entry", mode.getWidth(), mode.getHeight(),
					mode.refreshRateLabel(), mode.getRedBits() + mode.getGreenBits() + mode.getBlueBits()));
			},
			new OptionInstance.IntRange(-1, monitor != null ? monitor.modeCount() - 1 : -1),
			initial,
			value -> {
				if (monitor != null) window.setPreferredFullscreenVideoMode(value == -1 ? Optional.empty() : Optional.of(monitor.mode(value)));
			});
	}

	// ---- screen ----

	/** Sodium's content box: the whole screen when small; up to 555 wide and centred on a wide one; 6 off top and bottom on a tall one. */
	private void box() {
		int min = 355 + 150, max = 355 + 200, from = min + 100, to = max + 100;
		this.boxW = this.width;
		this.insetX = this.width > from;
		if (this.insetX) this.boxW = this.width < to ? min + (int) ((float) (this.width - from) / (to - from) * (max - min)) : max;
		this.boxH = this.height;
		this.insetY = this.height > 312 && this.insetX;
		if (this.insetY) this.boxH = this.height - 12;
		this.boxX = (this.width - this.boxW) / 2;
		this.boxY = (this.height - this.boxH) / 2;
	}

	@Override
	protected void init() {
		this.box();
		this.restart = this.restartRequired();
		int topClear = TOP_BAR + (this.insetY ? 5 : 0);
		// the search bar along the top
		net.minecraft.client.gui.components.EditBox search = new net.minecraft.client.gui.components.EditBox(this.font, this.boxX + TEXT_PAD, this.boxY + 6, this.boxW - 2 * TEXT_PAD, 12,
			text("search", "Search options..."));
		search.setBordered(false);
		search.setHint(text("search", "Search options...").copy().withColor(Flat.TEXT_OFF));
		search.setValue(this.query);
		search.setResponder(q -> {
			this.query = q.strip();
			this.rebuildList();
		});
		this.search = this.addRenderableWidget(search);
		// the page list down the left: mcopt's header, its pages, then Minecraft's own screen
		int y = this.boxY + topClear;
		this.addRenderableWidget(new SidebarEntry(-1, this.boxX, y, PAGE_HEADER));
		y += PAGE_HEADER;
		for (int i = 0; i < this.pages.size(); i++, y += ROW) this.addRenderableWidget(new SidebarEntry(i, this.boxX, y, ROW));
		this.addRenderableWidget(new SidebarEntry(-2, this.boxX, y, ROW));
		// Sodium puts the action buttons beside Done, or above it on a middling width, and keeps room under the list on a narrow one
		boolean stack = this.boxW > 422 && this.boxW < 422 + 135, reserve = this.boxW < 422;
		this.listX = this.boxX + PAGE_LIST_W;
		this.listY = this.boxY + TOP_BAR + 5;
		this.listH = this.boxH - TOP_BAR - (reserve ? 30 : 5) - (this.insetY ? 0 : 5);
		this.tipX = this.listX + LIST_W;
		this.tipY = this.boxY + TOP_BAR + (this.insetY ? 3 : 0);
		this.tipW = this.boxX + this.boxW - this.tipX - (this.insetX ? 0 : 3);
		this.tipH = this.boxY + this.boxH - this.tipY - (this.insetY ? 0 : 3);
		int closeX = this.boxX + this.boxW - BUTTON_W - (this.insetX ? 0 : 5), closeY = this.boxY + this.boxH - (this.insetY ? 0 : 5) - BUTTON_H;
		int dx = stack ? 0 : -(5 + BUTTON_W), dy = stack ? -(5 + BUTTON_H) : 0;
		int rowX = closeX + dx, rowY = stack ? closeY + dy : this.boxY + this.boxH - (5 + BUTTON_H);
		this.doneButton = this.addRenderableWidget(Flat.style(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(closeX, closeY, BUTTON_W, BUTTON_H).build(), Flat.Kind.BUTTON));
		this.applyButton = this.addRenderableWidget(Flat.style(Button.builder(text("apply", "Apply"), b -> this.apply()).bounds(rowX, rowY, BUTTON_W, BUTTON_H).build(), Flat.Kind.BUTTON));
		this.undoButton = this.addRenderableWidget(Flat.style(Button.builder(text("undo", "Undo"), b -> this.undo()).bounds(rowX + dx, rowY + dy, BUTTON_W, BUTTON_H).build(), Flat.Kind.BUTTON));
		this.rebuildList();
		this.updateButtons();
	}

	/** The option list: every page in one list under its header (the page list scrolls to a page), only the matches while searching. */
	private void rebuildList() {
		double scroll = this.query.isEmpty() ? lastScroll : 0; // (the new list's own setup scrolls it to 0 and would overwrite this)
		if (this.rows != null) this.removeWidget(this.rows);
		this.widgets.clear();
		OptionList list = new OptionList(this.minecraft, LIST_W, this.listH, this.listY);
		list.modHeader();
		for (Page page : this.pages) {
			list.section(page.title());
			page.fill().accept(list);
		}
		if (this.query.isEmpty()) list.endSpace(this.listH);
		list.updateSizeAndPosition(LIST_W, this.listH, this.listX, this.listY);
		list.setScrollAmount(scroll);
		this.rows = this.addRenderableWidget(list);
	}

	/** A row's name matches the search (always, with no search). */
	private boolean matches(Component name) {
		return this.query.isEmpty() || name.getString().toLowerCase(java.util.Locale.ROOT).contains(this.query.toLowerCase(java.util.Locale.ROOT));
	}

	@Override
	protected void addOptions() {
		// (init() above builds the pages; OptionsSubScreen's single list isn't used)
	}

	@Override
	protected void repositionElements() {
		this.applyUnsavedChanges();
		this.rebuildWidgets();
	}

	/** The page whose part of the list is in view (or being scrolled to). */
	private int currentPage() {
		return this.rows == null ? 0 : this.rows.currentSection();
	}

	private void openVanilla() {
		this.applyUnsavedChanges();
		if (this.dirty()) this.apply();
		vanillaPass = true;
		this.minecraft.gui.setScreen(new VideoSettingsScreen(this.lastScreen, this.minecraft, this.options));
	}

	/** Sliders that apply on release (render distance and the like) apply now. */
	private void applyUnsavedChanges() {
		for (AbstractWidget w : this.widgets.values()) if (w instanceof OptionInstance.OptionInstanceSliderButton<?> slider) slider.applyUnsavedValue();
	}

	/** Vanilla changed an option behind the screen (a graphics preset, an option set to custom): its copy and widget follow. */
	@Override
	public void resetOption(OptionInstance<?> option) {
		if (this.applying) return;
		this.sync(option);
	}

	@SuppressWarnings("unchecked")
	private <T> void sync(OptionInstance<T> option) {
		OptionInstance<T> copy = (OptionInstance<T>) this.pending.get(option);
		if (copy != null) copy.set(option.get());
		if (this.widgets.get(option) instanceof ResettableOptionWidget w) w.resetValue();
	}

	/** As Sodium's: Apply only with changes, Undo shown only with changes, Done only without (apply or undo first). */
	private void updateButtons() {
		boolean dirty = this.dirty();
		if (this.applyButton != null) this.applyButton.active = dirty;
		if (this.undoButton != null) this.undoButton.setVisible(dirty);
		if (this.doneButton != null) this.doneButton.active = !dirty;
	}

	@Override
	public void tick() {
		if (this.widgets.get(this.options.maxAnisotropyBit()) instanceof AbstractWidget w) {
			w.active = this.pendingCopy(this.options.textureFiltering()).get() == TextureFilteringMethod.ANISOTROPIC;
		}
		// (F11 changes fullscreen behind the screen: vanilla's screen is told, this one looks)
		if (this.options.fullscreen().get() != this.lastFullscreen) {
			this.lastFullscreen = this.options.fullscreen().get();
			if (this.fullscreenModeChoice != null) {
				this.fullscreenModeChoice.set(this.currentFullscreen());
				this.sync(this.fullscreenModeChoice);
			}
		}
		this.updateButtons();
		super.tick();
	}

	/** Done (or Esc) applies what's pending, then closes. */
	@Override
	public void onClose() {
		this.applyUnsavedChanges();
		if (this.dirty()) this.apply();
		this.minecraft.getWindow().changeFullscreenVideoMode();
		this.minecraft.gui.setScreen(this.lastScreen);
	}

	@Override
	public void removed() {
		if (this.options.mipmapLevels().get() != this.oldMipmaps || this.options.maxAnisotropyBit().get() != this.oldAnisotropyBit
			|| this.options.textureFiltering().get() != this.oldTextureFiltering) {
			this.minecraft.updateMaxMipLevel(this.options.mipmapLevels().get());
			this.minecraft.delayTextureReload();
		}
		super.removed();
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (!super.mouseClicked(event, doubleClick)) return false;
		if (this.gpuWarnlistManager.isShowingWarning()) this.improvedTransparencyWarning();
		return true;
	}

	/** Vanilla's warning when improved transparency is turned on with a GPU on its warnlist (VideoSettingsScreen.mouseClicked). */
	private void improvedTransparencyWarning() {
		Component option = Component.translatable("options.improvedTransparency").withStyle(ChatFormatting.ITALIC);
		List<Component> message = new ArrayList<>(List.of(Component.translatable("options.graphics.warning.message", option, option), CommonComponents.NEW_LINE));
		String renderer = this.gpuWarnlistManager.getRendererWarnings(), vendor = this.gpuWarnlistManager.getVendorWarnings(),
			version = this.gpuWarnlistManager.getVersionWarnings();
		if (renderer != null) message.addAll(List.of(CommonComponents.NEW_LINE, Component.translatable("options.graphics.warning.renderer", renderer).withStyle(ChatFormatting.GRAY)));
		if (vendor != null) message.addAll(List.of(CommonComponents.NEW_LINE, Component.translatable("options.graphics.warning.vendor", vendor).withStyle(ChatFormatting.GRAY)));
		if (version != null) message.addAll(List.of(CommonComponents.NEW_LINE, Component.translatable("options.graphics.warning.version", version).withStyle(ChatFormatting.GRAY)));
		this.minecraft.gui.setScreen(new UnsupportedGraphicsWarningScreen(Component.translatable("options.graphics.warning.title").withStyle(ChatFormatting.RED), message,
			ImmutableList.of(new UnsupportedGraphicsWarningScreen.ButtonOption(Component.translatable("options.graphics.warning.accept"), b -> {
				this.options.improvedTransparency().set(true);
				this.minecraft.levelExtractor.allChanged();
				this.gpuWarnlistManager.dismissWarning();
				this.minecraft.gui.setScreen(this);
			}), new UnsupportedGraphicsWarningScreen.ButtonOption(Component.translatable("options.graphics.warning.cancel"), b -> {
				this.gpuWarnlistManager.dismissWarning();
				this.options.improvedTransparency().set(false);
				this.resetOption(this.options.improvedTransparency());
				this.minecraft.gui.setScreen(this);
			}))) {
		});
	}

	// ---- drawing ----

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		// the search bar's backing, and the page list's gradient
		graphics.fill(this.boxX, this.boxY, this.boxX + this.boxW, this.boxY + TOP_BAR, Flat.BG_DEFAULT);
		int sideY = this.boxY + TOP_BAR + (this.insetY ? 5 : 0);
		graphics.fillGradient(this.boxX, sideY, this.boxX + PAGE_LIST_W, this.boxY + this.boxH, Flat.BG_LIGHT, Flat.BG_DEFAULT);
		if (this.restart || this.options.isRestartRequiredToApplyVideoSettings()) {
			Component restart = Component.translatable("options.restartRequired");
			graphics.text(this.font, restart, this.boxX + this.boxW - TEXT_PAD - this.font.width(restart), this.boxY + 6, RED);
		}
		super.extractRenderState(graphics);
		this.extractTooltip(graphics);
	}

	private boolean restartRequired() {
		if (!configOr("profile", Profile.name()).equals(Profile.name())) return true;
		return changed("mcopt.metal", "true")
			|| changed("mcopt.own.int.entityCull", profileDefault(Profile.name(), "mcopt.own.int.entityCull"))
			|| changed("mcopt.cpu.cube", profileDefault(Profile.name(), "mcopt.cpu.cube"))
			|| changed("mcopt.cpu.fogOcclusion", profileDefault(Profile.name(), "mcopt.cpu.fogOcclusion"))
			|| changed("mcopt.cpu.blockEntityCull", profileDefault(Profile.name(), "mcopt.cpu.blockEntityCull"))
			|| changed("mcopt.own.mesh.tPlanes", profileDefault(Profile.name(), "mcopt.own.mesh.tPlanes"))
			|| changed("mcopt.own.mesh.tTopo", profileDefault(Profile.name(), "mcopt.own.mesh.tTopo"))
			|| changed("mcopt.own.mesh.tSplit", profileDefault(Profile.name(), "mcopt.own.mesh.tSplit"))
			|| changed("mcopt.own.sphereFog", profileDefault(Profile.name(), "mcopt.own.sphereFog"))
			|| changed("mcopt.cpu.fluidSmooth", profileDefault(Profile.name(), "mcopt.cpu.fluidSmooth"))
			|| changed("mcopt.cpu.fluidCull", profileDefault(Profile.name(), "mcopt.cpu.fluidCull"))
			|| changed("mcopt.cpu.minimapReuse", profileDefault(Profile.name(), "mcopt.cpu.minimapReuse"))
			|| changed("mcopt.cpu.fluidShape", profileDefault(Profile.name(), "mcopt.cpu.fluidShape"))
			|| changed("mcopt.cpu.noVignette", "false")
			|| changed("mcopt.cpu.entitySort", profileDefault(Profile.name(), "mcopt.cpu.entitySort"))
			|| changed("mcopt.own.mesh.leafCore", profileDefault(Profile.name(), "mcopt.own.mesh.leafCore"))
			|| changed("mcopt.own.frag.uoccHoldUs", profileDefault(Profile.name(), "mcopt.own.frag.uoccHoldUs"))
			|| changed("mcopt.mouse.raw", profileDefault(Profile.name(), "mcopt.mouse.raw"))
			|| changed("mcopt.cpu.itemSides", profileDefault(Profile.name(), "mcopt.cpu.itemSides"))
			|| changed("mcopt.cpu.animAll", profileDefault(Profile.name(), "mcopt.cpu.animAll"))
			|| changed("mcopt.own.int.animVisible", profileDefault(Profile.name(), "mcopt.own.int.animVisible"));
	}

	/** The file's value differs from what this launch runs with. */
	private static boolean changed(String key, String fallback) {
		return !configOr(key, fallback).equalsIgnoreCase(System.getProperty(key, fallback));
	}

	/**
	 * Sodium's tooltip: the hovered (else focused) option's description in a box to the right of the list, level with the option,
	 * with a small arrow pointing at it; between 100 and 200 wide, padded 4, lines 2 apart.
	 */
	private void extractTooltip(GuiGraphicsExtractor graphics) {
		WidgetRow row = this.rows == null ? null : this.rows.hovered();
		if (row == null || this.tipW < 20) return;
		Tooltip tooltip = ((WidgetTooltipAccess) row.widget).mcopt$tooltip().get();
		List<FormattedCharSequence> lines = new ArrayList<>();
		int boxW = Math.clamp(this.tipW - 5, 100, 200), textW = boxW - 8;
		if (tooltip != null) {
			for (Component message : ((TooltipAccess) (Object) tooltip).mcopt$messages()) lines.addAll(this.font.split(message, textW));
		} else if (row.description != null) lines.addAll(this.font.split(row.description, textW));
		if (row.restart) {
			if (!lines.isEmpty()) lines.add(FormattedCharSequence.EMPTY);
			lines.addAll(this.font.split(text("restart", "Applies after restarting the game.").copy().withColor(YELLOW), textW));
		}
		if (lines.isEmpty()) return;
		int lineH = this.font.lineHeight + 2, boxH = lines.size() * lineH + 8 - 2;
		int x = this.tipX + 5, rowMid = row.getY() + ROW / 2;
		int y = Math.clamp(row.getY(), this.tipY, Math.max(this.tipY, this.tipY + this.tipH - boxH));
		// over the list when there's no room beside it (Sodium's overlay mode: darker)
		boolean overlay = x + boxW > this.width;
		if (overlay) x = Math.max(0, this.width - boxW - 3);
		graphics.fill(x, y, x + boxW, y + boxH, overlay ? Flat.BG_OVERLAY : Flat.BG_LIGHT);
		if (!overlay) for (int i = 0; i < 5; i++) graphics.fill(x - 5 + i, rowMid - i - 1, x - 4 + i, rowMid + i, Flat.BG_LIGHT); // (the arrow)
		for (int i = 0; i < lines.size(); i++) graphics.text(this.font, lines.get(i), x + 4, y + 4 + i * lineH, WHITE);
	}

	// ---- widgets ----

	private record Page(Component title, Consumer<OptionList> fill) {
	}

	/**
	 * An entry of the page list, as Sodium's: index -1 mcopt's header (name and version), a page's index, -2 Minecraft's own screen.
	 * Hovered a faint highlight, selected darker with a 3 wide bar on the right; text in the theme's shades.
	 */
	private final class SidebarEntry extends AbstractButton {
		private final int index;

		SidebarEntry(int index, int x, int y, int height) {
			super(x, y, PAGE_LIST_W, height, index == -1 ? Component.literal("mcopt") : index == -2 ? Component.literal("▶ ").append(text("vanilla", "Minecraft's screen"))
				: VideoScreen.this.pages.get(index).title());
			this.index = index;
		}

		@Override
		public void onPress(InputWithModifiers input) {
			if (this.index == -2) VideoScreen.this.openVanilla();
			else if (this.index >= 0 && VideoScreen.this.rows != null) VideoScreen.this.rows.scrollToSection(this.index);
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics) {
			boolean selectable = this.index != -1, selected = this.index >= 0 && this.index == VideoScreen.this.currentPage();
			boolean hovered = selectable && this.isHovered();
			int x1 = this.getX(), y1 = this.getY(), x2 = this.getRight(), y2 = this.getBottom();
			graphics.fill(x1, y1, x2, y2, hovered ? Flat.BG_HIGHLIGHT : selected ? Flat.BG_DEFAULT : Flat.BG_LIGHT);
			if (selected) graphics.fill(x2 - 3, y1, x2, y2, Flat.LIGHTER);
			int color = !selected && selectable ? (hovered ? Flat.THEME : Flat.DARKER) : Flat.LIGHTER;
			int center = (y1 + y2) / 2;
			if (this.index == -1) {
				graphics.text(VideoScreen.this.font, this.getMessage(), x1 + 8, center - 10, color);
				graphics.text(VideoScreen.this.font, mcopt.metal.InstallHelp.class.getPackage().getImplementationVersion() instanceof String v ? v : "", x1 + 8, center + 1, color);
			} else {
				graphics.text(VideoScreen.this.font, this.getMessage(), x1 + 8, center - 4, color);
			}
			if (this.isFocused() && selectable) graphics.outline(x1, y1, x2 - x1, y2 - y1, Flat.BUTTON_BORDER);
		}

		@Override
		public boolean isActive() {
			return this.index != -1 && super.isActive();
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
			this.defaultButtonNarrationText(output);
		}
	}

	/** The option list: mcopt's header, each page's header and its options in groups, Sodium's sizes and colours. */
	private final class OptionList extends ContainerObjectSelectionList<Row> {
		/** The header of the page being filled, shown once one of its options matches the search. */
		private @Nullable Row pendingSection;
		private boolean groupStarted;

		OptionList(Minecraft minecraft, int width, int height, int y) {
			super(minecraft, width, height, y, ROW);
			this.centerListVertically = false;
		}

		void modHeader() {
			this.addEntry(new HeaderRow(Component.literal("mcopt").withStyle(ChatFormatting.BOLD), WHITE, Flat.BG_MEDIUM));
		}

		void option(OptionInstance<?> option) {
			this.option(option, null);
		}

		/** An option vanilla gives no tooltip: our description for the tooltip. */
		void option(OptionInstance<?> option, String key, String english) {
			this.option(option, text("desc." + key, english));
		}

		private void option(OptionInstance<?> option, @Nullable Component description) {
			Component name = option == VideoScreen.this.fullscreenModeChoice ? text("fullscreenMode", "Fullscreen Mode")
				: ((OptionInstanceAccess) (Object) option).mcopt$caption();
			if (!VideoScreen.this.matches(name)) return;
			AbstractWidget widget = VideoScreen.this.pendingCopy(option).createButton(VideoScreen.this.options, 0, 0, 200);
			VideoScreen.this.widgets.put(option, widget);
			this.add(new WidgetRow(widget, name, description, false));
		}

		void restart(AbstractWidget widget, Component name) {
			this.restart(widget, name, true);
		}

		/** One of mcopt's settings; restart: it applies after a restart (else at Apply). */
		void restart(AbstractWidget widget, Component name, boolean restart) {
			if (!VideoScreen.this.matches(name)) return;
			this.add(new WidgetRow(widget, name, null, restart));
		}

		private void add(WidgetRow row) {
			Flat.style(row.widget, row.widget instanceof AbstractSliderButton ? Flat.Kind.SLIDER
				: row.widget instanceof CycleButton<?> c && c.getValue() instanceof Boolean ? Flat.Kind.TOGGLE : Flat.Kind.VALUE);
			row.widget.setTooltipDelay(Duration.ofDays(365)); // (the tooltip box shows it: the hover one stays away)
			if (this.pendingSection != null) {
				if (!this.children().isEmpty()) this.addEntry(new GapRow(), PAGE_GAP);
				this.addEntry(this.pendingSection);
				this.addEntry(new GapRow(), GROUP_GAP);  // (Sodium sets every group off by 3, the page's first from its header too)
				this.pendingSection = null;
			}
			this.addEntry(row);
			this.groupStarted = true;
		}

		/** The space between two groups of options (Sodium's groups have no titles). */
		void gap() {
			if (VideoScreen.this.query.isEmpty() && this.groupStarted) this.addEntry(new GapRow(), GROUP_GAP);
			this.groupStarted = false;
		}

		/** Each page's header row, in page order (null for a page with no match). */
		private final List<@Nullable Row> sections = new ArrayList<>();

		void section(Component title) {
			HeaderRow row = new HeaderRow(title, Flat.LIGHTER, Flat.BG_DARKER);
			this.sections.add(row);
			this.pendingSection = row;
			this.groupStarted = false;
		}

		/** Room after the last page, so its header can scroll to the top like the others. */
		void endSpace(int listHeight) {
			Row last = this.sections.getLast();
			if (last == null || !this.children().contains(last)) return;
			int space = listHeight - (this.contentHeight() - this.offsetOf(last));
			if (space > 0) this.addEntry(new GapRow(), space);
		}

		/** Scroll position at which row sits at the top of the list. */
		private int offsetOf(Row row) {
			int y = 0;
			for (Row r : this.children()) {
				if (r == row) return y;
				y += r.getHeight();
			}
			return y;
		}

		/** Where an animated scroll is heading, or -1. */
		private double target = -1;
		private int targetSection = -1;
		private long animatedAt;

		void scrollToSection(int index) {
			Row section = this.sections.get(index);
			if (section == null || !this.children().contains(section)) return;
			VideoScreen.this.applyUnsavedChanges();
			this.target = Math.min(this.maxScrollAmount(), this.offsetOf(section));
			this.targetSection = index;
			this.animatedAt = net.minecraft.util.Util.getMillis();
		}

		int currentSection() {
			if (this.target >= 0) return this.targetSection;
			int current = 0;
			for (int i = 0; i < this.sections.size(); i++) {
				Row section = this.sections.get(i);
				if (section != null && this.children().contains(section) && this.offsetOf(section) <= this.scrollAmount() + 8) current = i;
			}
			return current;
		}

		@Override
		public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			this.target = -1; // (the wheel takes over from a page list jump)
			return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
		}

		@Override
		public void setScrollAmount(double scrollAmount) {
			super.setScrollAmount(scrollAmount);
			if (VideoScreen.this.query.isEmpty()) lastScroll = this.scrollAmount();
		}

		void info(Component text) {
			if (!VideoScreen.this.query.isEmpty()) return;
			for (FormattedCharSequence line : VideoScreen.this.font.split(text, this.getRowWidth() - INSET - 2 * TEXT_PAD)) this.addEntry(new TextRow(line), 12);
		}

		@Nullable WidgetRow hovered() {
			for (Row r : this.children()) {
				// (a row scrolled out of view keeps its last hover state: only rows drawn this frame count)
				if (r instanceof WidgetRow w && w.hot() && w.getY() + w.getHeight() > this.getY() && w.getY() < this.getBottom()) return w;
			}
			for (Row r : this.children()) {
				if (r instanceof WidgetRow w && w.widget.isFocused()) return w;
			}
			return null;
		}

		@Override
		public int getRowWidth() {
			return LIST_W - 5 - 7 - LIST_GAP;
		}

		@Override
		public int getRowLeft() {
			return this.getX() + LIST_GAP;
		}

		@Override
		protected void extractListBackground(GuiGraphicsExtractor graphics) {
		}

		@Override
		protected void extractListSeparators(GuiGraphicsExtractor graphics) {
		}

		@Override
		public void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
			if (this.target >= 0) {
				// ease towards the target, frame-rate independent (about 90% of the way in 0.15 s)
				long now = net.minecraft.util.Util.getMillis();
				double step = 1 - Math.exp(-(now - this.animatedAt) / 65.0);
				this.animatedAt = now;
				double next = this.scrollAmount() + (this.target - this.scrollAmount()) * step;
				if (Math.abs(this.target - next) < 0.5) {
					next = this.target;
					this.target = -1;
				}
				this.setScrollAmount(next);
			}
			super.extractWidgetRenderState(graphics);
		}

		/** Sodium's scrollbar: 7 wide, 5 right of the rows, a grey track and a lighter thumb. */
		@Override
		protected void extractScrollbar(GuiGraphicsExtractor graphics) {
			if (this.maxScrollAmount() <= 0) return;
			int x = this.getX() + LIST_W - 7, y = this.scrollBarY();
			graphics.fill(x, this.getY(), x + 7, this.getBottom(), 0x96323232);
			graphics.fill(x, y, x + 7, y + this.scrollerHeight(), 0x96646464);
		}

		@Override
		protected int scrollBarX() {
			return this.getX() + LIST_W - 7;
		}
	}

	private abstract static class Row extends ContainerObjectSelectionList.Entry<Row> {
		@Override
		public List<? extends GuiEventListener> children() {
			return List.of();
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of();
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
		}
	}

	/** Empty space: between groups, between pages, after the last page. */
	private static final class GapRow extends Row {
	}

	/** mcopt's header (bold, white on medium) or a page's header (the theme's light shade on darker), the row's full width. */
	private final class HeaderRow extends Row {
		private final Component title;
		private final int color, background;

		HeaderRow(Component title, int color, int background) {
			this.title = title;
			this.color = color;
			this.background = background;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
			int x = this.getX(), y = this.getY();
			graphics.fill(x, y, x + this.getWidth(), y + ROW, this.background);
			graphics.text(VideoScreen.this.font, this.title, x + TEXT_PAD, y + ROW / 2 - 4, this.color);
		}
	}

	/** A line of plain text (the renderer status), set in like the options. */
	private final class TextRow extends Row {
		private final FormattedCharSequence line;

		TextRow(FormattedCharSequence line) {
			this.line = line;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
			graphics.text(VideoScreen.this.font, this.line, this.getX() + INSET + TEXT_PAD, this.getY() + 2, Flat.TEXT_OFF);
		}
	}

	/**
	 * An option, as Sodium's: set in 3, a light bar (dark when hovered, outlined when focused), the name 6 in on the left and the
	 * control on the right: a tick box (on / off), the value (a cycle) or, for a slider, its value alone, right-aligned, until the
	 * row is hovered or focused: then the 90 x 10 slider with the value left of it (so the name has room the rest of the time). A
	 * tick box or a cycle takes clicks anywhere on the row; a slider on its track.
	 */
	private static final class WidgetRow extends Row {
		final AbstractWidget widget;
		final Component name;
		/** Shown when the widget has no tooltip of its own. */
		final @Nullable Component description;
		final boolean restart;
		private boolean hovered;

		WidgetRow(AbstractWidget widget, Component name, @Nullable Component description, boolean restart) {
			this.widget = widget;
			this.name = name;
			this.description = description;
			this.restart = restart;
		}

		boolean hot() {
			return this.hovered || this.widget.isHovered();
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
			net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
			this.hovered = hovered;
			int x = this.getX() + INSET, y = this.getY(), r = this.getX() + this.getWidth(), b = y + ROW, mid = y + ROW / 2;
			graphics.fill(x, y, r, b, (hovered || this.widget.isHovered()) && this.widget.active ? Flat.BG_HOVER : Flat.BG_LIGHT);
			if (this.widget.isFocused()) graphics.outline(x, y, r - x, ROW, WHITE);
			int controlW;
			if (this.widget instanceof AbstractSliderButton) {
				this.widget.setRectangle(90, 10, r - TEXT_PAD - 90, mid - 5);
				String value = Flat.value(this.widget);
				boolean slider = this.widget.active && (hovered || this.widget.isHovered() || this.widget.isFocused());
				Flat.showSlider(this.widget, slider);
				int valueX = slider ? this.widget.getX() - TEXT_PAD - font.width(value) : r - TEXT_PAD - font.width(value);
				graphics.text(font, value, valueX, mid - 4, this.widget.active ? WHITE : Flat.TEXT_OFF);
				controlW = (slider ? 90 + TEXT_PAD : 0) + font.width(value);
			} else {
				this.widget.setRectangle(r - x, ROW, x, y);
				controlW = Flat.kind(this.widget) == Flat.Kind.TOGGLE ? 10 : font.width(Flat.value(this.widget));
			}
			String name = this.name.getString();
			int nameW = r - x - controlW - 20 - TEXT_PAD;
			if (font.width(name) > nameW) name = font.plainSubstrByWidth(name, Math.max(0, nameW - font.width("..."))) + "...";
			graphics.text(font, name, x + TEXT_PAD, mid - 4, this.widget.active ? WHITE : Flat.TEXT_OFF);
			this.widget.extractRenderState(graphics);
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of(this.widget);
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of(this.widget);
		}
	}
}
