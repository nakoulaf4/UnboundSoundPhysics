package com.redsmods.sound_physics_perfected.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

/**
 * Built-in soundscape & acoustic presets.
 * Combines open-licensed AmbientSounds (LGPL-3.0), Atmosfera (Apache-2.0), and Presence Footsteps (MIT)
 * layers cleanly without overlapping duplicate ambience tracks.
 */
public enum SoundscapePreset implements NameableEnum {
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

    public boolean enablesAmbientSoundsLayer() {
        return this == UNBOUND_ALL_IN_ONE || this == AMBIENT_SOUNDS || this == DYNAMIC_SURROUNDINGS;
    }

    public boolean enablesAtmosferaLayer() {
        return this == UNBOUND_ALL_IN_ONE || this == ATMOSFERA;
    }

    public boolean enablesWeatherLayer() {
        return this == UNBOUND_ALL_IN_ONE
                || this == AMBIENT_SOUNDS
                || this == ATMOSFERA
                || this == DYNAMIC_SURROUNDINGS
                || this == IMMERSIVE_WEATHER;
    }

    public boolean enablesFootstepsLayer() {
        return this == UNBOUND_ALL_IN_ONE
                || this == PRESENCE_FOOTSTEPS
                || this == DYNAMIC_SURROUNDINGS;
    }

    public float weatherBoost() {
        return this == IMMERSIVE_WEATHER ? 1.25f : (this == DYNAMIC_SURROUNDINGS ? 1.10f : 1.0f);
    }

    public static SoundscapePreset fromName(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String norm = raw.trim().toLowerCase(java.util.Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "all", "all_in_one", "unbound", "unbound_all_in_one", "combined", "hybrid" -> UNBOUND_ALL_IN_ONE;
            case "ambientsounds", "ambient_sounds", "ambient" -> AMBIENT_SOUNDS;
            case "atmosfera", "atmosphere" -> ATMOSFERA;
            case "presence", "footsteps", "presence_footsteps", "presencefootsteps" -> PRESENCE_FOOTSTEPS;
            case "ds", "dynamic", "dynamic_surroundings", "dynamicsurroundings" -> DYNAMIC_SURROUNDINGS;
            case "weather", "immersive_weather", "immersiveweather" -> IMMERSIVE_WEATHER;
            case "vanilla", "vanilla_acoustic", "off", "none" -> VANILLA_ACOUSTIC;
            default -> null;
        };
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("yacl3.config.enum.SoundscapePreset." + key);
    }
}
