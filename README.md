# Unbound Sound Physics

A high-performance acoustic raytracing, OpenAL channel optimization, and integrated soundscape mod for Minecraft, powered by a zero-copy **Rust SIMD** native core with an identical zero-allocation **Pure-Java 17/21** fallback.

## Features

- **Rust SIMD Acoustic Core + Pure-Java Fallback**: Two-level hierarchical 3D Amanatides-Woo DDA across a `16x32x16` sliding toroidal voxel grid (`256x512x256` blocks, covering all 24 Overworld vertical sections with zero wraparound). Evaluates single sources in ~10-25 us on miss and <1 us on `2x2x2` spatial cache hit, with `0 B/tick` hot-loop heap allocations.
- **4-Bus OpenAL Soft EFX Reverb & Occlusion**:
  - Four simultaneous calibrated EAXReverb buses (`0.15s`, `0.55s`, `1.68s`, `4.142s`) driven by 32x4 per-source Fibonacci bounce raytracing.
  - 9-ray occlusion variation with dual-curve broadband and high-frequency absorption (low-frequency bass carry through walls).
  - Shared-airspace doorway and corridor 3D sound redirection.
  - Includes the OpenAL Soft `1.22.0-1.23.1` `AL_REFERENCE_DISTANCE` fix for Minecraft 1.21.1.
- **Expanded Audio Channels & Burst Pacing**:
  - Raises OpenAL Soft static (`255 -> 512`) and streaming (`8 -> 32`) channel pools so ambient loops, weather, footsteps, and combat never starve or cut out.
  - Zero-allocation per-tick duplicate burst coalescing (`2x2x2` cell) and startup pacing across ticks to eliminate main-thread stutters during explosions or dense mob farms.
- **5 Independent Built-in Audio Modules (Mix & Match Freely)**:
  - Bundles compressed Ogg Vorbis audio from **AmbientSounds** (LGPL-3.0), **Atmosfera** (Apache-2.0, ambient loops only), **Presence Footsteps** (MIT), and **Dynamic Surroundings** (MIT — biome beds, 36-file surface-aware weather bank, waterfalls, village ambience, cave slides, wildlife, and armor footsteps).
  - **Custom Mix (`custom_mix`, default)**: Toggle any combination independently in YACL or via `/usp toggle` / `/usp mix` (e.g. `AmbientSounds + Presence Footsteps`, `Dynamic Surroundings + Immersive Weather`, `Atmosfera` only, or all 5 together), each with its own volume slider and automatic headroom balancing.
  - **Quick Presets**: `custom_mix`, `unbound_all_in_one`, `ambient_sounds`, `atmosfera`, `presence_footsteps`, `dynamic_surroundings`, `immersive_weather`, and `vanilla_acoustic`.
  - Surface-aware weather plays distinct rain audio on leaves, glass, metal roofs, and water, plus sandstorms/blizzards and 3D rolling thunder, muffled indoors via the Rust raytracer's live room enclosure.
- **Automatic Resource Pack Preset Detection**:
  - Automatically scans installed resource packs for `sounds.json` and `.ogg` files and exposes them as selectable presets (`/usp presets`, `/usp preset <name>`).
  - Automatically defers overlapping built-in layers when standalone `AmbientSounds`, `Atmosfera`, `Presence Footsteps`, `SoundUnbound`, or sound resource packs (such as *Immersive Weather Sounds +* or *Dynamic Surroundings Remastered*) are installed.
- **16 Languages**: `en_us`, `ru_ru`, `uk_ua`, `es_es`, `fr_fr`, `de_de`, `pt_br`, `it_it`, `pl_pl`, `tr_tr`, `zh_cn`, `zh_tw`, `ja_jp`, `ko_kr`, `ar_sa`, `id_id`, `nl_nl`.

## Commands

- `/usp status` — active backend, eval latency, loaded sections, cache hit rate, active preset, burst stats, and last evaluated sound.
- `/usp presets` — list active modules, built-in presets, and auto-detected sound resource packs.
- `/usp preset <name>` — apply a built-in preset or activate a detected sound resource pack.
- `/usp toggle <ambient|atmosfera|ds|weather|footsteps|armor>` — toggle any audio module independently in Custom Mix mode.
- `/usp mix <modules...>` — enable an exact custom combination (e.g. `/usp mix ambient footsteps`, `/usp mix ds weather`, `/usp mix atmosfera`).
- `/usp compat` — inspect detected external audio mods and sound resource packs.
- `/usp backend <auto|native|java>` — switch acoustic engine backend at runtime.
- `/usp overlay` — toggle the F3 diagnostic line.
- `/usp reload` — reload backend, block acoustic cache, and resource pack presets.

## Universal Multi-Loader Builds

Every release provides one universal JAR per Minecraft version with bundled native SIMD libraries for Windows x64, Linux x64/ARM64, and macOS x64/ARM64:

| Minecraft | Loaders | Universal JAR |
| :--- | :--- | :--- |
| `1.20.1` | Fabric & Forge | `unbound_sound_physics-<ver>+1.20.1-universal.jar` |
| `1.21.1` | Fabric & NeoForge | `unbound_sound_physics-<ver>+1.21.1-universal.jar` |
| `1.21.3` | Fabric & NeoForge | `unbound_sound_physics-<ver>+1.21.3-universal.jar` |
| `1.21.6` | Fabric & NeoForge | `unbound_sound_physics-<ver>+1.21.6-universal.jar` |
| `1.21.9` | Fabric & NeoForge | `unbound_sound_physics-<ver>+1.21.9-universal.jar` |

## Building from Source

```bash
# 1. Fetch & compress open-licensed audio assets (requires ffmpeg + python3)
python3 scripts/fetch_audio_assets.py --out build/generated-audio

# 2. Build Rust native core + all Stonecutter targets
./gradlew build

# 3. Package universal multi-loader JARs
python3 scripts/package_universal.py --versions-dir versions --out-dir dist-universal --verify-audio
```

## License

Licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for upstream MIT, LGPL-3.0, and Apache-2.0 attributions.
