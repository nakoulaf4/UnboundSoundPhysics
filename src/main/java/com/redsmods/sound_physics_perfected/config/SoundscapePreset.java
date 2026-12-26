package com.redsmods.sound_physics_perfected.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * Soundscape preset selector.
 * CUSTOM_MIX (default) gives players complete freedom to enable or disable any combination
 * of AmbientSounds, Atmosfera, Presence Footsteps, Dynamic Surroundings, and Immersive Weather
 * independently via checkboxes, volume sliders, or /usp commands.
 */
public enum SoundscapePreset implements NameableEnum {
    CUSTOM_MIX("custom_mix"),
    UNBOUND_ALL_IN_ONE("unbound_all_in_one"),
    AMBIENT_SOUNDS("ambient_sounds"),
    ATMOSFERA("atmosfera"),
    PRESENCE_FOOTSTEPS("presence_footsteps"),
    DYNAMIC_SURROUNDINGS("dynamic_surroundings"),
    IMMERSIVE_WEATHER("immersive_weather"),
    VANILLA_ACOUSTIC("vanilla_acoustic");

    private final String key;

    SoundscapePreset(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public boolean enablesAmbientSounds(Config cfg) {
        if (this == CUSTOM_MIX) return cfg == null || cfg.enableAmbientSounds;
        return this == UNBOUND_ALL_IN_ONE || this == AMBIENT_SOUNDS;
    }

    public boolean enablesAtmosfera(Config cfg) {
        if (this == CUSTOM_MIX) return cfg == null || cfg.enableAtmosfera;
        return this == UNBOUND_ALL_IN_ONE || this == ATMOSFERA;
    }

    public boolean enablesDynamicSurroundings(Config cfg) {
        if (this == CUSTOM_MIX) return cfg == null || cfg.enableDynamicSurroundings;
        return this == UNBOUND_ALL_IN_ONE || this == DYNAMIC_SURROUNDINGS;
    }

    public boolean enablesImmersiveWeather(Config cfg) {
        if (this == CUSTOM_MIX) return cfg == null || cfg.enableImmersiveWeather;
        return this == UNBOUND_ALL_IN_ONE || this == IMMERSIVE_WEATHER || this == DYNAMIC_SURROUNDINGS || this == AMBIENT_SOUNDS;
    }

    public boolean enablesFootsteps(Config cfg) {
        if (this == CUSTOM_MIX) return cfg == null || cfg.enablePresenceFootsteps;
        return this == UNBOUND_ALL_IN_ONE || this == PRESENCE_FOOTSTEPS || this == DYNAMIC_SURROUNDINGS;
    }

    /**
     * Copies this preset's module flags onto the 5 individual toggles so players can start
     * from any preset and customize it freely afterwards.
     */
    public void applyTogglesTo(Config cfg) {
        if (cfg == null || this == CUSTOM_MIX) return;
        cfg.enableAmbientSounds = (this == UNBOUND_ALL_IN_ONE || this == AMBIENT_SOUNDS);
        cfg.enableAtmosfera = (this == UNBOUND_ALL_IN_ONE || this == ATMOSFERA);
        cfg.enableDynamicSurroundings = (this == UNBOUND_ALL_IN_ONE || this == DYNAMIC_SURROUNDINGS);
        cfg.enableImmersiveWeather = (this == UNBOUND_ALL_IN_ONE || this == IMMERSIVE_WEATHER || this == DYNAMIC_SURROUNDINGS || this == AMBIENT_SOUNDS);
        cfg.enablePresenceFootsteps = (this == UNBOUND_ALL_IN_ONE || this == PRESENCE_FOOTSTEPS || this == DYNAMIC_SURROUNDINGS);
    }

    public static SoundscapePreset fromName(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "custom", "custom_mix", "mix", "free" -> CUSTOM_MIX;
            case "all", "all_in_one", "unbound", "unbound_all_in_one", "combined", "hybrid" -> UNBOUND_ALL_IN_ONE;
            case "ambientsounds", "ambient_sounds", "ambient", "as" -> AMBIENT_SOUNDS;
            case "atmosfera", "atmosphere", "atmo" -> ATMOSFERA;
            case "presence", "footsteps", "presence_footsteps", "presencefootsteps", "pf" -> PRESENCE_FOOTSTEPS;
            case "ds", "dynamic", "dynamic_surroundings", "dynamicsurroundings", "dsr" -> DYNAMIC_SURROUNDINGS;
            case "weather", "immersive_weather", "immersiveweather", "iw" -> IMMERSIVE_WEATHER;
            case "vanilla", "vanilla_acoustic", "off", "none" -> VANILLA_ACOUSTIC;
            default -> null;
        };
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("yacl3.config.enum.SoundscapePreset." + key);
    }
}
