package io.github.w133y.bettersnow.config;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

/** A preview picture inside a settings tooltip (textures/gui/preview/*.png, 240x135). */
public record PreviewTooltip(Identifier pic) implements ClientTooltipComponent {
	/** Size in GUI pixels: wide enough to read, small enough for any GUI scale. */
	static final int W = 144, H = 81;
	private static final int TEX_W = 240, TEX_H = 135;

	/** What the tooltip carries; turned into a {@link PreviewTooltip} by the Fabric callback. */
	public record Data(Identifier pic) implements TooltipComponent {
	}

	@Override
	public int getHeight(Font font) {
		return H + 4;
	}

	@Override
	public int getWidth(Font font) {
		return W;
	}

	@Override
	public void extractImage(Font font, int x, int y, int w, int h, GuiGraphicsExtractor g) {
		g.blit(RenderPipelines.GUI_TEXTURED, pic, x, y + 1, 0f, 0f, W, H, TEX_W, TEX_H, TEX_W, TEX_H);
	}
}
