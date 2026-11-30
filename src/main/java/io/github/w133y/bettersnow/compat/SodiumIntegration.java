package io.github.w133y.bettersnow.compat;

import io.github.w133y.bettersnow.BetterSnow;
import io.github.w133y.bettersnow.config.BetterSnowConfig;
import io.github.w133y.bettersnow.config.ConfigOptions;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ModOptionsBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.StatefulOptionBuilder;

import java.util.EnumSet;

/** Adds Winter Coat pages to Sodium's video settings. Loaded only when Sodium is installed. */
public final class SodiumIntegration implements ConfigEntryPoint {
	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		ModOptionsBuilder mod = builder.registerOwnModOptions();
		for (ConfigOptions.Group g : ConfigOptions.Group.values()) {
			OptionGroupBuilder group = builder.createOptionGroup().setName(ConfigOptions.groupName(g));
			for (ConfigOptions.Opt o : ConfigOptions.ALL) {
				if (o.group() == g) {
					group.addOption(option(builder, o));
				}
			}
			mod.addPage(builder.createOptionPage().setName(ConfigOptions.groupName(g)).addOptionGroup(group));
		}
	}

	private static BetterSnowConfig cfg() {
		return BetterSnowConfig.get();
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static OptionBuilder option(ConfigBuilder builder, ConfigOptions.Opt opt) {
		StatefulOptionBuilder<?> b = switch (opt) {
			case ConfigOptions.Bool o -> builder.createBooleanOption(BetterSnow.id(o.key()))
				.setDefaultValue(o.get().apply(new BetterSnowConfig()))
				.setBinding(v -> o.set().accept(cfg(), v), () -> o.get().apply(cfg()));
			case ConfigOptions.Int o -> builder.createIntegerOption(BetterSnow.id(o.key()))
				.setRange(o.min(), o.max(), o.step())
				.setValueFormatter(v -> o.format().apply(v))
				.setDefaultValue(o.get().applyAsInt(new BetterSnowConfig()))
				.setBinding(v -> o.set().accept(cfg(), v), () -> o.get().applyAsInt(cfg()));
			case ConfigOptions.Choice o -> choice(builder, o);
		};
		b.setName(opt.name()).setTooltip(opt.description()).setStorageHandler(BetterSnowConfig::save);
		switch (opt.impact()) {
			case LOW -> b.setImpact(OptionImpact.LOW);
			case MEDIUM -> b.setImpact(OptionImpact.MEDIUM);
			case HIGH -> b.setImpact(OptionImpact.HIGH);
			case VARIES -> b.setImpact(OptionImpact.VARIES);
			case NONE -> { }
		}
		if (opt.remesh()) {
			b.setFlags(OptionFlag.REQUIRES_RENDERER_RELOAD);
		}
		return b;
	}

	private static <E extends Enum<E>> StatefulOptionBuilder<E> choice(ConfigBuilder builder, ConfigOptions.Choice<E> o) {
		return builder.createEnumOption(BetterSnow.id(o.key()), o.type())
			.setAllowedValues(EnumSet.allOf(o.type()))
			.setElementNameProvider(o::valueName)
			.setDefaultValue(o.get().apply(new BetterSnowConfig()))
			.setBinding(v -> o.set().accept(cfg(), v), () -> o.get().apply(cfg()));
	}
}
