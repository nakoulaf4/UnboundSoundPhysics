package com.redsmods.sound_physics_perfected.soundscape;

import com.redsmods.sound_physics_perfected.acoustic.core.AcousticFrameSnapshot;
import com.redsmods.sound_physics_perfected.acoustic.mc.AcousticPipeline;
import com.redsmods.sound_physics_perfected.compat.ModCompat;
import com.redsmods.sound_physics_perfected.config.Config;
import com.redsmods.sound_physics_perfected.config.SoundscapePreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in biome, cave, dimension, and weather soundscape engine powered by compressed
 * Vorbis assets from AmbientSounds (LGPL-3.0) and Atmosfera (Apache-2.0).
 *
 * Uses Unbound Sound Physics' live Rust acoustic enclosure score to smoothly muffle
 * outdoor wind/rain when stepping indoors and blend cavern resonance underground.
 */
public final class AmbientSoundscapeEngine {
    private static final AmbientSoundscapeEngine INSTANCE = new AmbientSoundscapeEngine();

    private final Map<String, AmbientLoopSoundInstance> activeLoops = new HashMap<>();
    private final Map<String, Float> desiredTargets = new HashMap<>();
    private final Map<String, SoundSource> desiredSources = new HashMap<>();
    private final Map<String, Float> desiredPitches = new HashMap<>();
    private final Map<String, SoundEvent> eventCache = new HashMap<>();

    private int tickCounter = 0;
    private int oneShotCooldown = 40;
    private String lastBiomeSummary = "none";

    private AmbientSoundscapeEngine() {}

    public static AmbientSoundscapeEngine getInstance() {
        return INSTANCE;
    }

    public String getLastBiomeSummary() {
        return lastBiomeSummary;
    }

    public int getActiveLoopCount() {
        return activeLoops.size();
    }

    public void stopAll() {
        for (AmbientLoopSoundInstance loop : activeLoops.values()) {
            loop.fadeOutAndStop();
        }
        activeLoops.clear();
        lastBiomeSummary = "stopped";
    }

    public void tick(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null) {
            if (!activeLoops.isEmpty()) stopAll();
            return;
        }
        tickCounter++;
        // Refresh auto-detected user resource pack presets periodically (cheap signature check)
        if ((tickCounter % 40) == 1) {
            ResourcePackPresetManager.refreshIfChanged();
        }
        if ((tickCounter % 10) != 0) {
            return;
        }

        Config cfg = Config.getInstance();
        if (cfg == null) return;
        SoundscapePreset preset = cfg.soundscapePreset != null ? cfg.soundscapePreset : SoundscapePreset.UNBOUND_ALL_IN_ONE;
        if (preset == SoundscapePreset.VANILLA_ACOUSTIC || preset == SoundscapePreset.PRESENCE_FOOTSTEPS) {
            fadeOutAll();
            lastBiomeSummary = preset.key();
            return;
        }

        boolean allowAS = preset.enablesAmbientSoundsLayer()
                && !ModCompat.hasExternalAmbientSounds()
                && !ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.AMBIENT);
        boolean allowAtmo = preset.enablesAtmosferaLayer()
                && !ModCompat.hasExternalAtmosfera()
                && !ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.AMBIENT);
        boolean allowWeather = preset.enablesWeatherLayer()
                && !ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.WEATHER);

        float ambVol = Math.max(0.0f, Math.min(2.0f, cfg.ambientVolume));
        float weaVol = Math.max(0.0f, Math.min(2.0f, cfg.weatherVolume)) * preset.weatherBoost();
        if (ambVol <= 0.01f && weaVol <= 0.01f) {
            fadeOutAll();
            return;
        }

        desiredTargets.clear();
        desiredSources.clear();
        desiredPitches.clear();

        BlockPos pos = player.blockPosition();
        String dim = level.dimension().location().getPath().toLowerCase(Locale.ROOT);
        Holder<Biome> biomeHolder = level.getBiome(pos);
        String biome = biomeHolder.unwrapKey().map(k -> k.location().getPath().toLowerCase(Locale.ROOT)).orElse("plains");
        float temp = biomeHolder.value().getBaseTemperature();

        int skyLight = level.getBrightness(LightLayer.SKY, pos);
        AcousticFrameSnapshot snap = AcousticPipeline.getInstance().getLatestSnapshot();
        float enclosure = (snap != null && snap.valid) ? snap.listenerEnclosure : (skyLight <= 3 ? 0.85f : 0.1f);
        boolean underwater = player.isUnderWater();
        boolean underground = !underwater && skyLight <= 2 && pos.getY() < 60;
        boolean indoors = !underwater && !underground && (skyLight <= 5 || enclosure > 0.60f);
        float outdoorFactor = underwater ? 0.0f : (underground ? 0.0f : (indoors ? 0.25f : 1.0f));

        long dayTime = level.getDayTime() % 24000L;
        boolean isNight = dayTime >= 13000L && dayTime <= 23000L;
        boolean raining = level.isRaining() && dim.equals("overworld");
        boolean thundering = level.isThundering() && dim.equals("overworld");
        boolean snowy = temp < 0.15f;

        lastBiomeSummary = dim + "/" + biome + (underwater ? " [water]" : underground ? " [cave]" : indoors ? " [indoor]" : isNight ? " [night]" : " [day]");

        // 1. UNDERWATER
        if (underwater && ambVol > 0.01f) {
            if (allowAS) {
                String ev = pos.getY() < 45 ? "as.water.underwater_deep" : "as.water.underwater";
                addLoop(ev, SoundSource.AMBIENT, 0.70f * ambVol, 1.0f);
            } else if (allowAtmo) {
                addLoop("atmo.water.ripples", SoundSource.AMBIENT, 0.55f * ambVol, 0.75f);
            }
        }
        // 2. NETHER
        else if (dim.contains("nether") && ambVol > 0.01f) {
            if (allowAS) {
                addLoop("as.dimension.nether", SoundSource.AMBIENT, 0.55f * ambVol, 1.0f);
                addLoop("as.cave.underworld", SoundSource.AMBIENT, 0.40f * ambVol, 1.0f);
            } else if (allowAtmo) {
                addLoop("atmo.wind.rumble", SoundSource.AMBIENT, 0.55f * ambVol, 0.80f);
            }
        }
        // 3. THE END
        else if (dim.contains("end") && ambVol > 0.01f) {
            if (allowAS) {
                addLoop("as.dimension.end", SoundSource.AMBIENT, 0.60f * ambVol, 1.0f);
            } else if (allowAtmo) {
                addLoop("atmo.wind.rumble", SoundSource.AMBIENT, 0.50f * ambVol, 0.72f);
            }
        }
        // 4. UNDERGROUND / CAVES
        else if (underground && ambVol > 0.01f) {
            if (biome.contains("deep_dark")) {
                if (allowAS) addLoop("as.cave.deep_dark", SoundSource.AMBIENT, 0.65f * ambVol, 1.0f);
            } else if (biome.contains("lush")) {
                if (allowAS) addLoop("as.cave.lush", SoundSource.AMBIENT, 0.55f * ambVol, 1.0f);
                if (allowAtmo) addLoop("atmo.cave.drips", SoundSource.AMBIENT, 0.40f * ambVol, 1.0f);
            } else if (pos.getY() < 0) {
                if (allowAS) addLoop("as.cave.deep", SoundSource.AMBIENT, 0.55f * ambVol, 1.0f);
                if (allowAtmo) addLoop("atmo.cave.distant_drips", SoundSource.AMBIENT, 0.45f * ambVol, 1.0f);
            } else {
                if (allowAS) addLoop("as.cave.base", SoundSource.AMBIENT, 0.48f * ambVol, 1.0f);
                if (allowAtmo) addLoop("atmo.cave.drips", SoundSource.AMBIENT, 0.38f * ambVol, 1.0f);
            }
        }
        // 5. OVERWORLD SURFACE BIOMES
        else if (ambVol > 0.01f) {
            float surfaceGain = outdoorFactor * ambVol;
            if (surfaceGain > 0.03f) {
                // In UNBOUND_ALL_IN_ONE mode, Atmosfera provides lush continuous biome beds while
                // AmbientSounds provides crisp spatial wildlife/weather/dimension accents (zero duplicate mud!)
                boolean useAtmoBed = allowAtmo;
                boolean useAsBed = allowAS && !allowAtmo;

                if (biome.contains("pale_garden")) {
                    if (allowAS) addLoop("as.dimension.pale_garden", SoundSource.AMBIENT, 0.55f * surfaceGain, 1.0f);
                } else if (biome.contains("jungle") || biome.contains("bamboo")) {
                    if (useAtmoBed) {
                        addLoop(isNight ? "atmo.rainforest.night" : "atmo.rainforest.day", SoundSource.AMBIENT, 0.58f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop(isNight ? "as.animals.birds_jungle_night" : "as.animals.birds_jungle", SoundSource.AMBIENT, 0.55f * surfaceGain, 1.0f);
                    }
                } else if (biome.contains("swamp") || biome.contains("mangrove")) {
                    if (useAtmoBed) {
                        addLoop(isNight ? "atmo.swamp.night" : "atmo.swamp.day", SoundSource.AMBIENT, 0.55f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop("as.animals.crickets_swamp", SoundSource.AMBIENT, 0.50f * surfaceGain, 1.0f);
                    }
                } else if (biome.contains("desert") || biome.contains("badlands") || biome.contains("mesa")) {
                    if (useAtmoBed) {
                        addLoop("atmo.desert.wind", SoundSource.AMBIENT, 0.52f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop(biome.contains("badlands") ? "as.wind.mesa" : "as.animals.cicadas_desert", SoundSource.AMBIENT, 0.50f * surfaceGain, 1.0f);
                    }
                } else if (biome.contains("ocean") || biome.contains("beach") || biome.contains("shore")) {
                    if (useAtmoBed) {
                        addLoop("atmo.shore.waves", SoundSource.AMBIENT, 0.58f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop(biome.contains("ocean") ? "as.water.ocean" : "as.water.beach", SoundSource.AMBIENT, 0.55f * surfaceGain, 1.0f);
                    }
                } else if (biome.contains("river")) {
                    if (useAtmoBed) {
                        addLoop("atmo.water.river", SoundSource.AMBIENT, 0.52f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop("as.water.beach", SoundSource.AMBIENT, 0.42f * surfaceGain, 1.05f);
                    }
                } else if (biome.contains("forest") || biome.contains("taiga") || biome.contains("grove") || biome.contains("cherry")) {
                    if (useAtmoBed) {
                        addLoop(isNight ? "atmo.forest.night" : "atmo.forest.day", SoundSource.AMBIENT, 0.54f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop(isNight ? "as.animals.crickets_night" : "as.animals.birds", SoundSource.AMBIENT, 0.50f * surfaceGain, 1.0f);
                    }
                } else if (snowy || biome.contains("peak") || biome.contains("frozen") || biome.contains("ice")) {
                    if (allowAS) {
                        addLoop("as.wind.howling", SoundSource.AMBIENT, 0.46f * surfaceGain, 1.0f);
                    } else if (allowAtmo) {
                        addLoop("atmo.wind.surface", SoundSource.AMBIENT, 0.46f * surfaceGain, 1.0f);
                    }
                } else if (biome.contains("mushroom")) {
                    if (allowAS) {
                        addLoop("as.animals.cicadas_mushroom", SoundSource.AMBIENT, 0.48f * surfaceGain, 1.0f);
                    }
                } else {
                    // Plains / savanna / meadow / sunflower / general surface
                    if (useAtmoBed) {
                        addLoop(isNight ? "atmo.common.night_crickets" : "atmo.grassland.day", SoundSource.AMBIENT, 0.50f * surfaceGain, 1.0f);
                    } else if (useAsBed) {
                        addLoop(isNight ? "as.animals.crickets_night" : "as.animals.birds", SoundSource.AMBIENT, 0.48f * surfaceGain, 1.0f);
                    }
                }

                // High altitude mountain wind (Y >= 104)
                if (pos.getY() >= 104) {
                    float altFactor = Math.min(1.0f, (pos.getY() - 104) / 64.0f);
                    String windEv = allowAS ? "as.wind.heavy" : (allowAtmo ? "atmo.wind.surface" : null);
                    if (windEv != null) {
                        addLoop(windEv, SoundSource.AMBIENT, 0.55f * altFactor * surfaceGain, 1.0f);
                    }
                }
            }
        }

        // 6. WEATHER LAYER (Rain / Storm / Wind + Indoor Muffling)
        if (allowWeather && weaVol > 0.01f && !underwater && !underground && raining) {
            float weatherAtten = 1.0f;
            float weatherPitch = 1.0f;
            if (indoors && cfg.indoorRainMuffling) {
                weatherAtten = Math.max(0.22f, 1.0f - enclosure * 0.72f);
                weatherPitch = 0.84f; // Warm indoor low-frequency rain resonance
            }
            if (snowy) {
                if (allowAS) {
                    addLoop("as.wind.howling", SoundSource.WEATHER, 0.55f * weatherAtten * weaVol, weatherPitch);
                } else if (allowAtmo) {
                    addLoop("atmo.wind.surface", SoundSource.WEATHER, 0.55f * weatherAtten * weaVol, weatherPitch);
                }
            } else if (!biome.contains("desert") && !biome.contains("savanna") && !biome.contains("badlands")) {
                if (allowAS) {
                    addLoop("as.weather.rain", SoundSource.WEATHER, 0.62f * weatherAtten * weaVol, weatherPitch);
                    if (thundering) {
                        addLoop("as.weather.storm", SoundSource.WEATHER, 0.58f * weatherAtten * weaVol, weatherPitch);
                    }
                } else if (allowAtmo) {
                    addLoop("atmo.wind.rumble", SoundSource.WEATHER, 0.48f * weatherAtten * weaVol, weatherPitch);
                }
            }
        }

        applyLoopTargets();

        // 7. SPATIAL 3D ONE-SHOTS (birds, owls, wolves, frogs, seagulls, cave water drops)
        // Played at real 3D offsets around the player so they pass through our Rust 4-bus EFX raytracer!
        if (allowAS && ambVol > 0.05f && !raining) {
            oneShotCooldown -= 10;
            if (oneShotCooldown <= 0) {
                RandomSource rng = level.getRandom();
                oneShotCooldown = 80 + rng.nextInt(140); // every ~4-11 seconds
                String oneShot = pickSpatialOneShot(dim, biome, underground, underwater, isNight, rng);
                if (oneShot != null) {
                    playSpatialOneShot(player, oneShot, 0.45f * ambVol, 0.90f + rng.nextFloat() * 0.22f, rng);
                }
            }
        }
    }

    private String pickSpatialOneShot(String dim, String biome, boolean underground, boolean underwater, boolean isNight, RandomSource rng) {
        if (!dim.equals("overworld")) return null;
        if (underwater) {
            return (biome.contains("ocean") && rng.nextInt(3) == 0) ? "as.animals.whale" : null;
        }
        if (underground) {
            return "as.cave.water";
        }
        if (biome.contains("beach") || biome.contains("ocean") || biome.contains("shore")) {
            return isNight ? null : "as.animals.seagull";
        }
        if (biome.contains("swamp") || biome.contains("mangrove")) {
            return "as.animals.frog";
        }
        if (biome.contains("taiga") || biome.contains("spruce")) {
            return isNight ? (rng.nextBoolean() ? "as.animals.wolf" : "as.animals.owl") : "as.animals.crow";
        }
        if (biome.contains("forest") || biome.contains("plains") || biome.contains("meadow") || biome.contains("cherry")) {
            if (isNight) {
                return rng.nextBoolean() ? "as.animals.owl" : "as.animals.cricket";
            }
            return rng.nextInt(4) == 0 ? "as.animals.dove" : "as.animals.birds_oneshot";
        }
        return null;
    }

    private void playSpatialOneShot(LocalPlayer player, String eventKey, float volume, float pitch, RandomSource rng) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        SoundManager sm = mc.getSoundManager();
        if (sm == null) return;
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dist = 7.0 + rng.nextDouble() * 14.0;
        double x = player.getX() + Math.cos(angle) * dist;
        double y = player.getEyeY() + (rng.nextDouble() - 0.3) * 5.0;
        double z = player.getZ() + Math.sin(angle) * dist;
        SoundEvent ev = getOrCreateEvent(eventKey);
        SimpleSoundInstance inst = new SimpleSoundInstance(ev, SoundSource.AMBIENT, volume, pitch, rng, x, y, z);
        sm.play(inst);
    }

    private void addLoop(String key, SoundSource source, float vol, float pitch) {
        if (vol <= 0.01f) return;
        desiredTargets.put(key, vol);
        desiredSources.put(key, source);
        desiredPitches.put(key, pitch);
    }

    private void applyLoopTargets() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        SoundManager sm = mc.getSoundManager();
        if (sm == null) return;

        // Fade out & prune obsolete loops
        Iterator<Map.Entry<String, AmbientLoopSoundInstance>> it = activeLoops.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, AmbientLoopSoundInstance> entry = it.next();
            String key = entry.getKey();
            AmbientLoopSoundInstance loop = entry.getValue();
            if (loop.isStopped()) {
                it.remove();
                continue;
            }
            Float target = desiredTargets.get(key);
            if (target == null || target <= 0.01f) {
                loop.fadeOutAndStop();
            } else {
                loop.setTarget(target, desiredPitches.getOrDefault(key, 1.0f));
            }
        }

        // Start newly active loops
        for (Map.Entry<String, Float> entry : desiredTargets.entrySet()) {
            String key = entry.getKey();
            if (activeLoops.containsKey(key)) continue;
            float vol = entry.getValue();
            if (vol <= 0.01f) continue;
            SoundEvent ev = getOrCreateEvent(key);
            SoundSource src = desiredSources.getOrDefault(key, SoundSource.AMBIENT);
            float pitch = desiredPitches.getOrDefault(key, 1.0f);
            AmbientLoopSoundInstance loop = new AmbientLoopSoundInstance(key, ev, src, vol, pitch);
            activeLoops.put(key, loop);
            sm.play(loop);
        }
    }

    private void fadeOutAll() {
        Iterator<Map.Entry<String, AmbientLoopSoundInstance>> it = activeLoops.entrySet().iterator();
        while (it.hasNext()) {
            AmbientLoopSoundInstance loop = it.next().getValue();
            if (loop.isStopped()) {
                it.remove();
            } else {
                loop.fadeOutAndStop();
            }
        }
    }

    private SoundEvent getOrCreateEvent(String key) {
        return eventCache.computeIfAbsent(key, k -> {
            ResourceLocation rl = makeRl(k);
            return SoundEvent.createVariableRangeEvent(rl);
        });
    }

    private static ResourceLocation makeRl(String path) {
        //? if >=1.21 {
        return ResourceLocation.fromNamespaceAndPath("unbound_sound_physics", path);
        //?} else {
        /*return new ResourceLocation("unbound_sound_physics", path);*/
        //?}
    }
}
