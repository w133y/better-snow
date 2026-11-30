package io.github.w133y.bettersnow.test;

import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/** Game-test calls that differ between Minecraft versions (this copy is for 26.2). */
final class TestMc {
	private TestMc() {
	}

	static void hideHud(Minecraft mc) {
		if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
	}

	static Screen screen(Minecraft mc) {
		return mc.gui.screen();
	}

	static void setScreen(Minecraft mc, Screen screen) {
		mc.gui.setScreen(screen);
	}

	static void waitForChunksRender(TestSingleplayerContext sp) {
		sp.getConnection().waitForChunksRender();
	}

	/** A 1280x720 screenshot named {@code name}. */
	static void shot(ClientGameTestContext context, String name) {
		context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720).disableCounterPrefix());
	}
}
