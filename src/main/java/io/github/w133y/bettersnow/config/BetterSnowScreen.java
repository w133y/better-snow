package io.github.w133y.bettersnow.config;

import com.mojang.serialization.Codec;
import io.github.w133y.bettersnow.BetterSnow;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Settings screen in the style of the vanilla options menus (opened from Mod Menu). */
public final class BetterSnowScreen extends OptionsSubScreen {
	private final BetterSnowConfig working;
	private final BetterSnowConfig original;
	/** Which option each row widget stands for (for the preview). */
	private final java.util.Map<OptionInstance<?>, ConfigOptions.Opt> shown = new java.util.LinkedHashMap<>();
	/** Preview picture size (16:9). */

	public BetterSnowScreen(Screen parent) {
		super(parent, net.minecraft.client.Minecraft.getInstance().options, Component.translatable("bettersnow.title"));
		this.original = BetterSnowConfig.get().copy();
		this.working = BetterSnowConfig.get().copy();
	}

	@Override
	protected void addOptions() {
		shown.clear();
		for (ConfigOptions.Group g : ConfigOptions.Group.values()) {
			this.list.addHeader(ConfigOptions.groupName(g));
			List<OptionInstance<?>> row = new ArrayList<>();
			for (ConfigOptions.Opt o : ConfigOptions.ALL) {
				if (o.group() == g) {
					OptionInstance<?> inst = toInstance(o);
					shown.put(inst, o);
					row.add(inst);
				}
			}
			this.list.addSmall(row.toArray(OptionInstance[]::new));
		}
	}

	private void changed(ConfigOptions.Opt o) {
		if (o.group() == ConfigOptions.Group.PERFORMANCE && !o.key().equals("preset")
			|| o.group() == ConfigOptions.Group.ANIMATIONS) {
			working.preset = BetterSnowConfig.Preset.CUSTOM;
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private OptionInstance<?> toInstance(ConfigOptions.Opt opt) {
		String caption = "bettersnow.option." + opt.key();
		OptionInstance.TooltipSupplier tooltip = OptionInstance.cachedConstantTooltip(opt.tooltip());
		return switch (opt) {
			case ConfigOptions.Bool b -> OptionInstance.createBoolean(caption, tooltip, b.get().apply(working), v -> {
				b.set().accept(working, (Boolean) v);
				changed(b);
			});
			case ConfigOptions.Int i -> new OptionInstance<Integer>(caption, tooltip,
				(cap, v) -> Options.genericValueLabel(cap, i.format().apply(v)),
				new OptionInstance.IntRange(i.min() / i.step(), i.max() / i.step()).xmap(v -> v * i.step(), v -> v / i.step(), false),
				Codec.INT, i.get().applyAsInt(working), v -> {
					i.set().accept(working, v);
					changed(i);
				});
			case ConfigOptions.Choice c -> choice(c, caption, tooltip);
		};
	}

	private <E extends Enum<E>> OptionInstance<E> choice(ConfigOptions.Choice<E> c, String caption, OptionInstance.TooltipSupplier<E> tooltip) {
		List<E> values = Arrays.asList(c.type().getEnumConstants());
		Codec<E> codec = Codec.STRING.xmap(s -> Enum.valueOf(c.type(), s), Enum::name);
		return new OptionInstance<>(caption, tooltip, (cap, v) -> Options.genericValueLabel(cap, c.valueName(v)),
			new OptionInstance.Enum<>(values, codec), c.get().apply(working), v -> {
				c.set().accept(working, v);
				changed(c);
				if (c.key().equals("preset")) {
					// Presets change several other options: rebuild so they show the new values.
					this.minecraft.execute(this::rebuildWidgets);
				}
			});
	}

	/**
	 * The hovered option's tooltip with a picture of what it does: name, picture, description and
	 * PC load. Minecraft places it so it fits on screen at any GUI scale.
	 */
	@Override
	public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor g, int mouseX, int mouseY, float partial) {
		super.extractRenderState(g, mouseX, mouseY, partial);
		ConfigOptions.Opt hovered = null;
		for (var e : shown.entrySet()) {
			net.minecraft.client.gui.components.AbstractWidget w = this.list.findOption(e.getKey());
			if (w != null && w.isHovered()) {
				hovered = e.getValue();
				break;
			}
		}
		net.minecraft.resources.Identifier pic = hovered == null ? null : hovered.preview();
		if (pic == null || this.minecraft.getResourceManager().getResource(pic).isEmpty()) {
			return; // the option's own text tooltip
		}
		List<net.minecraft.util.FormattedCharSequence> lines = new ArrayList<>();
		lines.add(hovered.name().copy().withStyle(net.minecraft.ChatFormatting.WHITE).getVisualOrderText());
		lines.addAll(this.font.split(hovered.tooltip(), PreviewTooltip.W));
		g.setTooltipForNextFrame(this.font, lines, java.util.Optional.of(new PreviewTooltip.Data(pic)),
			net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner.INSTANCE, mouseX, mouseY, true, null);
	}

	@Override
	public void onClose() {
		super.onClose();
		boolean remesh = false;
		for (ConfigOptions.Opt o : ConfigOptions.ALL) {
			if (o.remesh() && !value(o, original).equals(value(o, working))) {
				remesh = true;
				break;
			}
		}
		BetterSnowConfig.set(working);
		if (remesh) {
			BetterSnow.remeshAll();
		}
	}

	private static Object value(ConfigOptions.Opt o, BetterSnowConfig c) {
		return switch (o) {
			case ConfigOptions.Bool b -> b.get().apply(c);
			case ConfigOptions.Int i -> i.get().applyAsInt(c);
			case ConfigOptions.Choice<?> ch -> ch.get().apply(c);
		};
	}
}
