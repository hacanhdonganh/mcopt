package mcopt.metal.ui;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import mcopt.metal.mixin.ui.SliderAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import org.jspecify.annotations.Nullable;

/**
 * The video screen's look, Sodium's colours and controls (FlatWidgetMixin draws these widgets with it instead of vanilla's
 * sprites). VALUE: a cycle's value, right-aligned 6 in. TOGGLE: an on/off cycle as a 10 x 10 tick box. SLIDER: a 1 high track in
 * the theme's light shade with a 4 x 10 white thumb, only while its row is hovered or focused (showSlider). BUTTON: a flat button (darker when hovered, faint when inactive).
 */
public final class Flat {
	public enum Kind { VALUE, TOGGLE, SLIDER, BUTTON }

	// Sodium's palette (its Colors): the theme, a teal, in three shades, and black at set alphas
	static final int THEME = 0xFF94E4D3, LIGHTER = 0xFFCCFDEE, DARKER = 0xFF7A9E9E;
	static final int TEXT = 0xFFFFFFFF, TEXT_OFF = 0xFFAAAAAA;
	static final int BG_LIGHT = 0x40000000, BG_MEDIUM = 0x60000000, BG_DEFAULT = 0x90000000, BG_DARKER = 0xB0000000, BG_HOVER = 0xE0000000,
		BG_OVERLAY = 0xEA000000, BG_HIGHLIGHT = 0x08FFFFFF, BUTTON_BORDER = 0x8000FFEE;

	private static final Map<AbstractWidget, Kind> KINDS = Collections.synchronizedMap(new WeakHashMap<>());
	/** Sliders drawn as their value alone this frame (the row isn't hovered or focused, as Sodium's): their track and thumb aren't drawn. */
	private static final Map<AbstractWidget, Boolean> HIDDEN_SLIDERS = Collections.synchronizedMap(new WeakHashMap<>());

	private Flat() {
	}

	static <T extends AbstractWidget> T style(T widget, Kind kind) {
		KINDS.put(widget, kind);
		return widget;
	}

	/** Whether slider shows its track and thumb (the row draws its value either way). */
	static void showSlider(AbstractWidget slider, boolean shown) {
		if (shown) HIDDEN_SLIDERS.remove(slider);
		else HIDDEN_SLIDERS.put(slider, Boolean.TRUE);
	}

	public static @Nullable Kind kind(AbstractWidget widget) {
		return KINDS.isEmpty() ? null : KINDS.get(widget);
	}

	public static void draw(AbstractWidget w, Kind kind, GuiGraphicsExtractor g) {
		Font font = Minecraft.getInstance().font;
		int x = w.getX(), y = w.getY(), r = w.getRight(), b = w.getBottom(), mid = y + w.getHeight() / 2;
		switch (kind) {
			case VALUE -> {
				String value = value(w);
				g.text(font, value, r - 6 - font.width(value), mid - 4, w.active ? TEXT : TEXT_OFF);
			}
			case TOGGLE -> {
				boolean on = w instanceof CycleButton<?> c && Boolean.TRUE.equals(c.getValue());
				int bx = r - 6 - 10, by = mid - 5, color = !w.active ? TEXT_OFF : on ? THEME : TEXT;
				if (on) g.fill(bx + 2, by + 2, bx + 8, by + 8, color);
				g.outline(bx, by, 10, 10, color);
			}
			case SLIDER -> {
				if (HIDDEN_SLIDERS.containsKey(w)) return;
				double v = Math.clamp(((SliderAccess) w).mcopt$value(), 0, 1); // (a mod can set an option past its range: fullbright gamma)
				int track = y + 5, thumb = (int) (x + v * w.getWidth() - 2);
				g.fill(x, track, r, track + 1, w.active ? LIGHTER : TEXT_OFF);
				g.fill(thumb, y, thumb + 4, b, w.active ? TEXT : TEXT_OFF);
			}
			case BUTTON -> {
				g.fill(x, y, r, b, !w.active ? BG_LIGHT : (w.isHovered() || w.isFocused()) ? BG_HOVER : BG_DEFAULT);
				if (w.isFocused() && w.active) g.fill(x, b - 1, r, b, THEME);
				g.centeredText(font, w.getMessage(), (x + r) / 2, mid - 4, w.active ? TEXT : TEXT_OFF);
			}
		}
	}

	/** The control's value: its label ("Name: Value") without the name. */
	static String value(AbstractWidget w) {
		String s = w.getMessage().getString();
		int colon = s.indexOf(": ");
		return colon >= 0 ? s.substring(colon + 2) : s;
	}
}
