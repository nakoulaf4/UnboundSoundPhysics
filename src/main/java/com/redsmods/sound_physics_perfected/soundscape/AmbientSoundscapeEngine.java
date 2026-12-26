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
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Modular, user-customizable ambient & weather soundscape engine combining 4 independent
 * open-licensed sound modules (each independently toggleable with its own volume slider):
 *   1. AmbientSounds (LGPL-3.0)       — biomes, caves, dimensions, underwater, spatial wildlife
 *   2. Atmosfera (Apache-2.0)         — lush continuous stereo biome, wind, rustle, river, drip beds
 *   3. Dynamic Surroundings (MIT)     — biome beds, waterfalls, village, rock slides, ice, wildlife
 *   4. Immersive Weather (MIT + LGPL) — surface-aware rain (leaves/glass/metal/water/calm/heavy),
 *                                       sandstorms/blizzards, 3D rolling thunder, indoor muffling
 */
public final class AmbientSoundscapeEngine {
    private static final AmbientSoundscapeEngine INSTANCE = new AmbientSoundscapeEngine();

    private final Map<String, AmbientLoopSoundInstance> activeLoops = new HashMap<>();
    private final Map<String, Float> desiredTargets = new HashMap<>();
    private final Map<String, SoundSource> desiredSources = new HashMap<>();
    private final Map<String, Float> desiredPitches = new HashMap<>();
    private final Map<String, SoundEvent> eventCache = new HashMap<>();

    private int tickCounter = 0;
    private int asOneShotCooldown = 50;
    private int dsOneShotCooldown = 70;
    private int thunderCooldown = 90;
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
        if ((tickCounter % 40) == 1) {
            ResourcePackPresetManager.refreshIfChanged();
        }
        if ((tickCounter % 10) != 0) {
            return;
        }

        Config cfg = Config.getInstance();
        if (cfg == null) return;
        SoundscapePreset preset = cfg.soundscapePreset != null ? cfg.soundscapePreset : SoundscapePreset.CUSTOM_MIX;

        boolean muteForPack = cfg.muteOverlappingBuiltInForResourcePacks;
        boolean allowAS = preset.enablesAmbientSounds(cfg)
                && !ModCompat.hasExternalAmbientSounds()
                && !(muteForPack && ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.AMBIENT));
        boolean allowAtmo = preset.enablesAtmosfera(cfg)
                && !ModCompat.hasExternalAtmosfera()
                && !(muteForPack && ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.AMBIENT));
        boolean allowDS = preset.enablesDynamicSurroundings(cfg)
                && !(muteForPack && ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.OVERHAUL));
        boolean allowIW = preset.enablesImmersiveWeather(cfg)
                && !(muteForPack && ResourcePackPresetManager.activePackOverrides(ResourcePackPresetManager.PackKind.WEATHER));

        float asVol = allowAS ? clampVol(cfg.ambientVolume) : 0.0f;
        float atmoVol = allowAtmo ? clampVol(cfg.atmosferaVolume) : 0.0f;
        float dsVol = allowDS ? clampVol(cfg.dynamicSurroundingsVolume) : 0.0f;
        float iwVol = allowIW ? clampVol(cfg.weatherVolume) : 0.0f;

        if (asVol <= 0.01f && atmoVol <= 0.01f && dsVol <= 0.01f && iwVol <= 0.01f) {
            fadeOutAll();
            lastBiomeSummary = preset.key();
            return;
        }

        // Gentle headroom scaling when 2 or 3 ambient bed modules are active simultaneously
        int activeAmbModules = (asVol > 0.01f ? 1 : 0) + (atmoVol > 0.01f ? 1 : 0) + (dsVol > 0.01f ? 1 : 0);
        float headroom = activeAmbModules <= 1 ? 1.0f : (float) (1.0 / Math.sqrt(activeAmbModules));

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
        float outdoorFactor = underwater ? 0.0f : (underground ? 0.0f : (indoors ? 0.28f : 1.0f));

        long dayTime = level.getDayTime() % 24000L;
        boolean isNight = dayTime >= 13000L && dayTime <= 23000L;
        boolean isDawn = dayTime < 2000L || dayTime > 23000L;
        boolean raining = level.isRaining() && dim.equals("overworld");
        boolean thundering = level.isThundering() && dim.equals("overworld");
        boolean snowy = temp < 0.15f;

        // Cheap local 5x5x5 probe for surface-aware rain, foliage rustle, waterfalls, village, ice, soul sand
        LocalScan scan = scanSurroundings(level, pos);

        lastBiomeSummary = dim + "/" + biome + (underwater ? " [water]" : underground ? " [cave]" : indoors ? " [indoor]" : isNight ? " [night]" : " [day]");

        // =========================================================================
        // MODULE 1: AmbientSounds (LGPL-3.0)
        // =========================================================================
        if (asVol > 0.01f) {
            float g = asVol * headroom;
            if (underwater) {
                addLoop(pos.getY() < 45 ? "as.water.underwater_deep" : "as.water.underwater", SoundSource.AMBIENT, 0.68f * g, 1.0f);
            } else if (dim.contains("nether")) {
                addLoop("as.dimension.nether", SoundSource.AMBIENT, 0.52f * g, 1.0f);
                addLoop("as.cave.underworld", SoundSource.AMBIENT, 0.36f * g, 1.0f);
            } else if (dim.contains("end")) {
                addLoop("as.dimension.end", SoundSource.AMBIENT, 0.58f * g, 1.0f);
            } else if (underground) {
                if (biome.contains("deep_dark")) addLoop("as.cave.deep_dark", SoundSource.AMBIENT, 0.64f * g, 1.0f);
                else if (biome.contains("lush")) addLoop("as.cave.lush", SoundSource.AMBIENT, 0.54f * g, 1.0f);
                else if (pos.getY() < 0) addLoop("as.cave.deep", SoundSource.AMBIENT, 0.54f * g, 1.0f);
                else addLoop("as.cave.base", SoundSource.AMBIENT, 0.48f * g, 1.0f);
            } else if (outdoorFactor > 0.05f) {
                float sg = g * outdoorFactor;
                if (biome.contains("pale_garden")) addLoop("as.dimension.pale_garden", SoundSource.AMBIENT, 0.55f * sg, 1.0f);
                else if (biome.contains("jungle") || biome.contains("bamboo")) addLoop(isNight ? "as.animals.birds_jungle_night" : "as.animals.birds_jungle", SoundSource.AMBIENT, 0.50f * sg, 1.0f);
                else if (biome.contains("swamp") || biome.contains("mangrove")) addLoop("as.animals.crickets_swamp", SoundSource.AMBIENT, 0.48f * sg, 1.0f);
                else if (biome.contains("badlands") || biome.contains("mesa")) addLoop("as.wind.mesa", SoundSource.AMBIENT, 0.48f * sg, 1.0f);
                else if (biome.contains("desert")) addLoop("as.animals.cicadas_desert", SoundSource.AMBIENT, 0.48f * sg, 1.0f);
                else if (biome.contains("ocean")) addLoop("as.water.ocean", SoundSource.AMBIENT, 0.52f * sg, 1.0f);
                else if (biome.contains("beach") || biome.contains("shore")) addLoop("as.water.beach", SoundSource.AMBIENT, 0.50f * sg, 1.0f);
                else if (biome.contains("mushroom")) addLoop("as.animals.cicadas_mushroom", SoundSource.AMBIENT, 0.46f * sg, 1.0f);
                else if (snowy || biome.contains("peak") || biome.contains("frozen")) addLoop("as.wind.howling", SoundSource.AMBIENT, 0.46f * sg, 1.0f);
                else addLoop(isNight ? "as.animals.crickets_night" : "as.animals.birds", SoundSource.AMBIENT, 0.46f * sg, 1.0f);

                if (pos.getY() >= 104) {
                    float alt = Math.min(1.0f, (pos.getY() - 104) / 64.0f);
                    addLoop("as.wind.heavy", SoundSource.AMBIENT, 0.52f * alt * sg, 1.0f);
                }
            }
        }

        // =========================================================================
        // MODULE 2: Atmosfera (Apache-2.0) — Distinct lush continuous biome beds
        // =========================================================================
        if (atmoVol > 0.01f) {
            float g = atmoVol * headroom;
            if (underwater) {
                addLoop("atmo.water.ripples", SoundSource.AMBIENT, 0.55f * g, 0.72f);
            } else if (dim.contains("nether") || dim.contains("end")) {
                addLoop("atmo.wind.rumble", SoundSource.AMBIENT, 0.52f * g, dim.contains("end") ? 0.72f : 0.85f);
            } else if (underground) {
                addLoop(pos.getY() < 0 ? "atmo.cave.distant_drips" : "atmo.cave.drips", SoundSource.AMBIENT, 0.56f * g, 1.0f);
            } else if (outdoorFactor > 0.05f) {
                float sg = g * outdoorFactor;
                if (biome.contains("jungle") || biome.contains("bamboo")) {
                    addLoop(isNight ? "atmo.rainforest.night" : "atmo.rainforest.day", SoundSource.AMBIENT, 0.62f * sg, 1.0f);
                } else if (biome.contains("swamp") || biome.contains("mangrove")) {
                    addLoop(isNight ? "atmo.swamp.night" : "atmo.swamp.day", SoundSource.AMBIENT, 0.58f * sg, 1.0f);
                } else if (biome.contains("desert") || biome.contains("badlands") || biome.contains("mesa")) {
                    addLoop("atmo.desert.wind", SoundSource.AMBIENT, 0.58f * sg, 1.0f);
                } else if (biome.contains("ocean") || biome.contains("beach") || biome.contains("shore")) {
                    addLoop("atmo.shore.waves", SoundSource.AMBIENT, 0.62f * sg, 1.0f);
                } else if (biome.contains("river")) {
                    addLoop("atmo.water.river", SoundSource.AMBIENT, 0.60f * sg, 1.0f);
                } else if (biome.contains("forest") || biome.contains("taiga") || biome.contains("grove") || biome.contains("cherry")) {
                    addLoop(isNight ? "atmo.forest.night" : "atmo.forest.day", SoundSource.AMBIENT, 0.60f * sg, 1.0f);
                } else if (snowy || biome.contains("peak") || biome.contains("frozen")) {
                    addLoop("atmo.wind.surface", SoundSource.AMBIENT, 0.56f * sg, 1.0f);
                } else {
                    addLoop(isNight ? "atmo.common.night_crickets" : "atmo.grassland.day", SoundSource.AMBIENT, 0.58f * sg, 1.0f);
                }

                // Atmosfera's signature nearby foliage/grass rustle & river layers
                if (scan.nearLeaves) {
                    addLoop("atmo.leaves.rustle", SoundSource.AMBIENT, 0.34f * sg, 1.0f);
                } else if (scan.nearGrass) {
                    addLoop("atmo.grass.rustle", SoundSource.AMBIENT, 0.30f * sg, 1.0f);
                }
                if (scan.nearWater && !biome.contains("ocean") && !biome.contains("beach")) {
                    addLoop("atmo.water.ripples", SoundSource.AMBIENT, 0.38f * sg, 1.0f);
                }
            }
        }

        // =========================================================================
        // MODULE 3: Dynamic Surroundings (MIT — OreCruncher)
        // =========================================================================
        if (dsVol > 0.01f) {
            float g = dsVol * headroom;
            if (underwater) {
                String uw = biome.contains("deep_ocean") ? "ds.underwater.deepocean"
                        : biome.contains("ocean") ? "ds.underwater.ocean"
                        : biome.contains("river") ? "ds.underwater.river"
                        : "ds.underwater.water";
                addLoop(uw, SoundSource.AMBIENT, 0.62f * g, 1.0f);
            } else if (dim.contains("nether")) {
                addLoop("ds.dimension.nether", SoundSource.AMBIENT, 0.58f * g, 1.0f);
            } else if (dim.contains("end")) {
                addLoop("ds.dimension.end", SoundSource.AMBIENT, 0.58f * g, 1.0f);
            } else if (underground) {
                addLoop("ds.underground.ambient", SoundSource.AMBIENT, 0.56f * g, 1.0f);
            } else if (outdoorFactor > 0.05f) {
                float sg = g * outdoorFactor;
                if (biome.contains("dark_forest") || biome.contains("old_growth")) addLoop("ds.outside.deep_forest", SoundSource.AMBIENT, 0.56f * sg, 1.0f);
                else if (biome.contains("forest") || biome.contains("taiga") || biome.contains("grove")) addLoop("ds.outside.forest", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else if (biome.contains("jungle") || biome.contains("bamboo")) addLoop("ds.outside.jungle", SoundSource.AMBIENT, 0.56f * sg, 1.0f);
                else if (biome.contains("swamp") || biome.contains("mangrove")) addLoop("ds.outside.bog", SoundSource.AMBIENT, 0.56f * sg, 1.0f);
                else if (biome.contains("savanna")) addLoop(isNight ? "ds.outside.savanna_night" : "ds.outside.savanna_day", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else if (biome.contains("ocean")) addLoop("ds.outside.ocean", SoundSource.AMBIENT, 0.56f * sg, 1.0f);
                else if (biome.contains("beach") || biome.contains("shore")) addLoop("ds.outside.beach", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else if (biome.contains("river")) addLoop("ds.outside.river", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else if (biome.contains("desert") || biome.contains("badlands")) addLoop("ds.outside.desert_wind", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else if (snowy || biome.contains("frozen") || biome.contains("peak")) addLoop("ds.outside.arctic_wind", SoundSource.AMBIENT, 0.54f * sg, 1.0f);
                else addLoop(isNight ? "ds.outside.crickets" : "ds.outside.plains", SoundSource.AMBIENT, 0.52f * sg, 1.0f);

                if (pos.getY() >= 96) {
                    addLoop("ds.outside.wind", SoundSource.AMBIENT, 0.45f * sg, 1.0f);
                }
            }

            // Iconic Dynamic Surroundings waterfall roar whenever near flowing water!
            if (!underwater && scan.nearWaterfall) {
                addLoop("ds.stream.waterfall", SoundSource.AMBIENT, 0.58f * dsVol, 1.0f);
            }
        }

        // =========================================================================
        // MODULE 4: Immersive Weather (Surface-Aware 36-File Weather Bank)
        // =========================================================================
        if (iwVol > 0.01f && !underwater && !underground && raining) {
            float weatherAtten = 1.0f;
            float weatherPitch = 1.0f;
            if (indoors && cfg.indoorRainMuffling) {
                weatherAtten = Math.max(0.24f, 1.0f - enclosure * 0.70f);
                weatherPitch = 0.85f;
            }
            float wg = iwVol * weatherAtten;

            if (snowy || biome.contains("desert") || biome.contains("badlands")) {
                // Sandstorm in desert/badlands or howling snow blizzard in cold biomes!
                addLoop("iw.dust", SoundSource.WEATHER, 0.62f * wg, snowy ? 1.05f : 0.92f);
                if (allowAS) {
                    addLoop("as.wind.howling", SoundSource.WEATHER, 0.42f * wg, weatherPitch);
                }
            } else {
                // Surface-aware rain!
                if (scan.underGlass) {
                    addLoop("iw.rain.glass", SoundSource.WEATHER, 0.66f * wg, 1.0f);
                } else if (scan.underMetal) {
                    addLoop("iw.rain.metal", SoundSource.WEATHER, 0.68f * wg, 1.0f);
                } else if (scan.nearLeaves) {
                    addLoop("iw.rain.leaves", SoundSource.WEATHER, 0.64f * wg, weatherPitch);
                } else if (scan.nearWater) {
                    addLoop("iw.rain.water", SoundSource.WEATHER, 0.64f * wg, weatherPitch);
                } else {
                    addLoop(thundering ? "iw.rain.medium" : "iw.rain.calm", SoundSource.WEATHER, 0.62f * wg, weatherPitch);
                }
                if (thundering) {
                    addLoop("as.weather.storm", SoundSource.WEATHER, 0.48f * wg, weatherPitch);
                }
            }
        }

        applyLoopTargets();

        // =========================================================================
        // SPATIAL 3D ONE-SHOTS (All pass through Rust 4-Bus EFX Raytracer!)
        // =========================================================================
        RandomSource rng = level.getRandom();

        // AmbientSounds spatial 3D wildlife & cave drips
        if (asVol > 0.05f && !raining) {
            asOneShotCooldown -= 10;
            if (asOneShotCooldown <= 0) {
                asOneShotCooldown = 80 + rng.nextInt(120);
                String ev = pickAsOneShot(dim, biome, underground, underwater, isNight, rng);
                if (ev != null) {
                    playSpatialOneShot(player, ev, SoundSource.AMBIENT, 0.50f * asVol, 0.90f + rng.nextFloat() * 0.22f, rng);
                }
            }
        }

        // Dynamic Surroundings spatial 3D wildlife, village, rock slides, ice crack, soul sand
        if (dsVol > 0.05f) {
            dsOneShotCooldown -= 10;
            if (dsOneShotCooldown <= 0) {
                dsOneShotCooldown = 70 + rng.nextInt(110);
                String ev = pickDsOneShot(dim, biome, underground, underwater, isNight, isDawn, raining, scan, rng);
                if (ev != null) {
                    playSpatialOneShot(player, ev, SoundSource.AMBIENT, 0.54f * dsVol, 0.92f + rng.nextFloat() * 0.18f, rng);
                }
            }
        }

        // Immersive Weather spatial 3D rolling thunder
        if (iwVol > 0.05f && thundering && !underwater && !underground) {
            thunderCooldown -= 10;
            if (thunderCooldown <= 0) {
                thunderCooldown = 110 + rng.nextInt(160);
                playSpatialOneShot(player, "iw.thunder", SoundSource.WEATHER, 0.72f * iwVol, 0.85f + rng.nextFloat() * 0.30f, rng);
            }
        }
    }

    private static final class LocalScan {
        boolean nearLeaves;
        boolean nearGrass;
        boolean nearWater;
        boolean nearWaterfall;
        boolean underGlass;
        boolean underMetal;
        boolean nearVillageBlock;
        boolean onIce;
        boolean nearSoulSand;
    }

    private LocalScan scanSurroundings(ClientLevel level, BlockPos center) {
        LocalScan s = new LocalScan();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        // Check block directly underfoot for ice / soul sand
        BlockState feet = level.getBlockState(m.set(center.getX(), center.getY() - 1, center.getZ()));
        s.onIce = feet.is(BlockTags.ICE);

        // Check overhead roof blocks up to 8 blocks up for glass / metal / leaves rain surfaces
        for (int dy = 1; dy <= 8; dy++) {
            BlockState up = level.getBlockState(m.set(center.getX(), center.getY() + dy, center.getZ()));
            if (up.isAir()) continue;
            if (up.is(BlockTags.LEAVES)) {
                s.nearLeaves = true;
            } else if (up.getSoundType() == SoundType.GLASS) {
                s.underGlass = true;
                break;
            } else if (up.getSoundType() == SoundType.METAL || up.getSoundType() == SoundType.COPPER) {
                s.underMetal = true;
                break;
            } else {
                break;
            }
        }

        // Sparse 5x3x5 neighborhood scan (step 2 = only 27 block lookups every 0.5s, <5 us)
        for (int dx = -4; dx <= 4; dx += 2) {
            for (int dy = -1; dy <= 3; dy += 2) {
                for (int dz = -4; dz <= 4; dz += 2) {
                    BlockState st = level.getBlockState(m.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz));
                    if (st.isAir()) continue;
                    Block b = st.getBlock();
                    if (st.is(BlockTags.LEAVES)) s.nearLeaves = true;
                    if (b == Blocks.GRASS_BLOCK || b == Blocks.FERN || b == Blocks.LARGE_FERN) s.nearGrass = true;
                    if (b == Blocks.SOUL_SAND || b == Blocks.SOUL_SOIL) s.nearSoulSand = true;
                    if (b == Blocks.BELL || b == Blocks.ANVIL || b == Blocks.CHIPPED_ANVIL
                            || b == Blocks.SMITHING_TABLE || b == Blocks.BLAST_FURNACE || st.is(BlockTags.BEDS)) {
                        s.nearVillageBlock = true;
                    }
                    if (st.getFluidState().is(FluidTags.WATER)) {
                        s.nearWater = true;
                        if (!st.getFluidState().isSource()) {
                            s.nearWaterfall = true;
                        }
                    }
                }
            }
        }
        return s;
    }

    private String pickAsOneShot(String dim, String biome, boolean underground, boolean underwater, boolean isNight, RandomSource rng) {
        if (!dim.equals("overworld")) return null;
        if (underwater) return (biome.contains("ocean") && rng.nextInt(3) == 0) ? "as.animals.whale" : null;
        if (underground) return "as.cave.water";
        if (biome.contains("beach") || biome.contains("ocean") || biome.contains("shore")) return isNight ? null : "as.animals.seagull";
        if (biome.contains("swamp") || biome.contains("mangrove")) return "as.animals.frog";
        if (biome.contains("taiga") || biome.contains("spruce")) return isNight ? (rng.nextBoolean() ? "as.animals.wolf" : "as.animals.owl") : "as.animals.crow";
        if (biome.contains("forest") || biome.contains("plains") || biome.contains("meadow") || biome.contains("cherry")) {
            if (isNight) return rng.nextBoolean() ? "as.animals.owl" : "as.animals.cricket";
            return rng.nextInt(4) == 0 ? "as.animals.dove" : "as.animals.birds_oneshot";
        }
        return null;
    }

    private String pickDsOneShot(String dim, String biome, boolean underground, boolean underwater,
                                 boolean isNight, boolean isDawn, boolean raining, LocalScan scan, RandomSource rng) {
        if (dim.contains("nether")) {
            return (scan.nearSoulSand || biome.contains("soul_sand")) ? "ds.misc.soulsand" : null;
        }
        if (!dim.equals("overworld")) return null;
        if (underwater) return biome.contains("ocean") ? "ds.animals.whale" : null;
        if (underground) return rng.nextInt(3) == 0 ? "ds.underground.slide" : "ds.underground.droplet";
        if (scan.onIce && rng.nextInt(2) == 0) return "ds.misc.ice_crack";
        if (raining) return null;

        if (scan.nearVillageBlock && rng.nextInt(2) == 0) {
            if (isDawn) return "ds.village.rooster";
            return rng.nextBoolean() ? "ds.village.dog" : "ds.village.anvil";
        }
        if (biome.contains("beach") || biome.contains("ocean") || biome.contains("shore")) return isNight ? null : "ds.animals.seagull";
        if (biome.contains("river")) return rng.nextBoolean() ? "ds.birds.loon" : "ds.animals.bullfrog";
        if (biome.contains("swamp") || biome.contains("mangrove")) return "ds.animals.bullfrog";
        if (biome.contains("desert") || biome.contains("badlands") || biome.contains("savanna")) return isNight ? "ds.animals.coyote" : "ds.birds.eagle";
        if (biome.contains("peak") || biome.contains("hill") || biome.contains("mountain")) return isNight ? "ds.animals.wolf" : "ds.birds.eagle";
        if (biome.contains("forest") || biome.contains("taiga") || biome.contains("grove")) {
            if (isNight) return rng.nextBoolean() ? "ds.animals.owl" : "ds.animals.wolf";
            int r = rng.nextInt(4);
            return r == 0 ? "ds.birds.woodpecker" : (r == 1 ? "ds.birds.nightingale" : (r == 2 ? "ds.birds.crow" : "ds.birds.songbird"));
        }
        if (isNight) return "ds.animals.owl";
        return rng.nextBoolean() ? "ds.birds.songbird" : "ds.birds.eagle";
    }

    private void playSpatialOneShot(LocalPlayer player, String eventKey, SoundSource source, float volume, float pitch, RandomSource rng) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        SoundManager sm = mc.getSoundManager();
        if (sm == null) return;
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dist = 6.0 + rng.nextDouble() * 14.0;
        double x = player.getX() + Math.cos(angle) * dist;
        double y = player.getEyeY() + (rng.nextDouble() - 0.25) * 5.0;
        double z = player.getZ() + Math.sin(angle) * dist;
        SoundEvent ev = getOrCreateEvent(eventKey);
        SimpleSoundInstance inst = new SimpleSoundInstance(ev, source, volume, pitch, rng, x, y, z);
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
        return eventCache.computeIfAbsent(key, k -> SoundEvent.createVariableRangeEvent(makeRl(k)));
    }

    private static float clampVol(float v) {
        return Math.max(0.0f, Math.min(2.0f, v));
    }

    private static ResourceLocation makeRl(String path) {
        //? if >=1.21 {
        return ResourceLocation.fromNamespaceAndPath("unbound_sound_physics", path);
        //?} else {
        /*return new ResourceLocation("unbound_sound_physics", path);*/
        //?}
    }
}
