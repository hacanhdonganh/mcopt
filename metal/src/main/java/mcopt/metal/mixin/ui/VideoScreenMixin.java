package mcopt.metal.mixin.ui;

import mcopt.metal.ui.VideoScreen;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Wherever vanilla opens its video settings (Options, Mod Menu, other mods), mcopt's video screen opens instead. */
@Mixin(Gui.class)
abstract class VideoScreenMixin {
	@ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
	private Screen mcopt$videoScreen(Screen screen) {
		if (screen != null && screen.getClass() == VideoSettingsScreen.class && !VideoScreen.takeVanillaPass()) {
			return new VideoScreen(((OptionsSubScreenAccess) screen).mcopt$lastScreen());
		}
		return screen;
	}
}
