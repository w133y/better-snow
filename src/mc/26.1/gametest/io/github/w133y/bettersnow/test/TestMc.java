package io.github.w133y.bettersnow.test;

import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/** Game-test calls that differ between Minecraft versions (this copy is for 26.1). */
final class TestMc {
	private TestMc() {
	}

	static void hideHud(Minecraft mc) {
		mc.options.hideGui = true;
	}

	static Screen screen(Minecraft mc) {
		return mc.screen;
	}

	static void setScreen(Minecraft mc, Screen screen) {
		mc.setScreen(screen);
	}

	static void waitForChunksRender(TestSingleplayerContext sp) {
		sp.getClientLevel().waitForChunksRender();
	}

	/** A 1280x720 screenshot named {@code name}. */
	static void shot(ClientGameTestContext context, String name) {
		// Fabric's 26.1 screenshot frame runs only extract and render. Sodium prepares its terrain
		// uniforms in GameRenderer.update, so run that step as every real frame does.
		context.runOnClient(mc -> mc.gameRenderer.update(mc.getDeltaTracker(), true));
		context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720).disableCounterPrefix());
	}
}
