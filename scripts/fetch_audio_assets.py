#!/usr/bin/env python3
"""
Fetches and compresses open-licensed audio assets from pinned commits of 4 upstream projects:
  1. CreativeMD/AmbientSounds (LGPL-3.0)
  2. Leclowndu93150/Atmosfera (Apache-2.0, ambient/* only; music OST excluded)
  3. PaintNinja/Presence-Footsteps-Forge (MIT)
  4. OreCruncher/DynamicSurroundings (MIT — biome beds, 36-file surface-aware weather bank,
     waterfalls, village, wildlife, underground slides, ice/soulsand, and armor clank footsteps)

Re-encodes long ambient loops with ffmpeg libvorbis so all 5 selectable modules stay compact
(~28-32 MB raw -> ~60-66 MB per universal multi-loader JAR) and generates
assets/unbound_sound_physics/sounds.json with 100% verified sound event paths.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

MOD_ID = "unbound_sound_physics"

REPOS = {
    "ambientsounds": {
        "url": "https://codeload.github.com/CreativeMD/AmbientSounds/tar.gz/fd5ccc59c494a5d8639ee47b6b986a4ea0892050",
        "marker": "/assets/ambientsounds/sounds/",
    },
    "atmosfera": {
        "url": "https://codeload.github.com/Leclowndu93150/Atmosfera/tar.gz/b59b698fb13f16db394d17a2520a87d07515fa7b",
        "marker": "versions/1.20.1/common/src/main/resources/resourcepacks/dungeons/assets/atmosfera/sounds/ambient/",
    },
    "presencefootsteps": {
        "url": "https://codeload.github.com/PaintNinja/Presence-Footsteps-Forge/tar.gz/975736d208e0fd7edb20b49eb57ef2c4f4cafda4",
        "marker": "/assets/presencefootsteps/sounds/",
    },
    "dynamicsurroundings": {
        "url": "https://codeload.github.com/OreCruncher/DynamicSurroundings/tar.gz/76da37ae9cca488465fd29fe7b549338afe38dfd",
        "marker": "/assets/dsurround/sounds/",
    },
}

PF_SURFACES = {
    "grass": ["grass"],
    "dirt": ["dirt"],
    "sand": ["sand", "quicksand"],
    "gravel": ["gravel"],
    "stone": ["stone", "concrete"],
    "marble": ["marble"],
    "wood": ["wood", "deckwood", "bluntwood"],
    "squeakywood": ["squeakywood"],
    "leaves": ["leaves"],
    "snow": ["snow"],
    "ice": ["muffledice", "weakice"],
    "water": ["water"],
    "mud": ["mud"],
    "metalbox": ["metalbox", "metalbar"],
    "glass": ["glass"],
    "rug": ["rug"],
    "chain": ["chain"],
    "brush": ["brush"],
}

# DynamicSurroundings prefixes we want (excludes battle music tracks and duplicated footsteps)
DS_INCLUDE_PREFIXES = (
    "ambient/outside/",
    "ambient/weather/",
    "ambient/stream/",
    "ambient/underground/",
    "ambient/underwater/",
    "ambient/dimension/",
    "ambient/end/",
    "ambient/village/",
    "ambient/droplets/",
    "ambient/ice/",
    "ambient/soulsand/",
    "ambient/birds/",
    "ambient/frog/",
    "ambient/coyote/",
    "ambient/owl/",
    "ambient/wolf/",
    "ambient/whale/",
    "ambient/seagulls/",
    "footsteps/armor/",
)


def download_and_extract(repo_key: str, staging_dir: Path) -> list[tuple[str, Path]]:
    cfg = REPOS[repo_key]
    url = cfg["url"]
    marker = cfg["marker"]
    print(f"[audio] Downloading {repo_key} from pinned archive...")
    req = urllib.request.Request(url, headers={"User-Agent": "UnboundSoundPhysics-Builder/2.1"})
    with urllib.request.urlopen(req, timeout=180) as resp:
        data = resp.read()
    print(f"[audio] Downloaded {repo_key}: {len(data) / (1024 * 1024):.1f} MB archive")

    extracted: list[tuple[str, Path]] = []
    out_base = staging_dir / repo_key
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tf:
        for member in tf.getmembers():
            if not member.isfile() or not member.name.endswith(".ogg"):
                continue
            idx = member.name.find(marker)
            if idx < 0:
                continue
            rel = member.name[idx + len(marker):].replace("\\", "/")
            if not rel or ".." in rel:
                continue
            if repo_key == "presencefootsteps" and rel.startswith("water_stereofix/"):
                continue
            if repo_key == "dynamicsurroundings" and not rel.startswith(DS_INCLUDE_PREFIXES):
                continue
            dest = out_base / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            fobj = tf.extractfile(member)
            if fobj is None:
                continue
            with open(dest, "wb") as fout:
                shutil.copyfileobj(fobj, fout)
            extracted.append((rel, dest))
    print(f"[audio] Extracted {len(extracted)} .ogg files from {repo_key}")
    return extracted


def transcode_ogg(task: tuple[Path, Path, str, str, bool]) -> tuple[str, int, bool]:
    src, dst, quality_or_bitrate, sample_rate, force_mono = task
    dst.parent.mkdir(parents=True, exist_ok=True)
    if force_mono and src.stat().st_size <= 9_000:
        shutil.copy2(src, dst)
        return (str(dst), dst.stat().st_size, False)
    cmd = [
        "ffmpeg", "-y", "-v", "error",
        "-i", str(src),
        "-vn", "-map_metadata", "-1",
        "-c:a", "libvorbis",
        "-ar", sample_rate,
    ]
    if quality_or_bitrate.endswith("k"):
        cmd.extend(["-b:a", quality_or_bitrate])
    else:
        cmd.extend(["-q:a", quality_or_bitrate])
    if force_mono:
        cmd.extend(["-ac", "1"])
    cmd.append(str(dst))
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0 or not dst.is_file() or dst.stat().st_size == 0:
        shutil.copy2(src, dst)
        return (str(dst), dst.stat().st_size, True)
    return (str(dst), dst.stat().st_size, False)


def pick_matching(files: list[str], prefix: str, exclude_substr: tuple[str, ...] = ()) -> list[str]:
    return [f for f in sorted(files) if f.startswith(prefix) and not any(ex in f for ex in exclude_substr)]


def to_sound_id(rel_under_sounds: str) -> str:
    stem = rel_under_sounds[:-4] if rel_under_sounds.endswith(".ogg") else rel_under_sounds
    return f"{MOD_ID}:{stem}"


def make_event(sound_rels: list[str], stream: bool) -> dict:
    entries = [{"name": to_sound_id(rel), "stream": True} if stream else to_sound_id(rel) for rel in sound_rels]
    return {"sounds": entries}


def main() -> int:
    parser = argparse.ArgumentParser(description="Fetch and compress open-licensed Vorbis audio pack.")
    parser.add_argument("--out", type=Path, default=Path("build/generated-audio"))
    parser.add_argument("--ambient-quality", default="-1")
    parser.add_argument("--workers", type=int, default=max(2, min(8, os.cpu_count() or 4)))
    args = parser.parse_args()

    if shutil.which("ffmpeg") is None:
        print("ERROR: ffmpeg not found on PATH", file=sys.stderr)
        return 1

    assets_root = args.out / "assets" / MOD_ID
    sounds_root = assets_root / "sounds"
    if assets_root.exists():
        shutil.rmtree(assets_root)
    sounds_root.mkdir(parents=True, exist_ok=True)

    tasks: list[tuple[Path, Path, str, str, bool]] = []
    as_rels: list[str] = []
    atmo_rels: list[str] = []
    ds_rels: list[str] = []
    pf_by_folder: dict[str, list[str]] = {}

    with tempfile.TemporaryDirectory(prefix="usp-audio-") as tmp:
        tmp_dir = Path(tmp)
        as_files = download_and_extract("ambientsounds", tmp_dir)
        atmo_files = download_and_extract("atmosfera", tmp_dir)
        pf_files = download_and_extract("presencefootsteps", tmp_dir)
        ds_files = download_and_extract("dynamicsurroundings", tmp_dir)

        # 1. AmbientSounds (LGPL-3.0) — mono 22kHz VBR q=0 (~24 kbps, clean spatial & compact)
        for rel, src in as_files:
            out_rel = f"as/{rel}"
            as_rels.append(out_rel)
            tasks.append((src, sounds_root / out_rel, "0", "22050", True))

        # 2. Atmosfera (Apache-2.0, ambient/* only) — stereo 22kHz 32kbps to preserve stereo field
        for rel, src in atmo_files:
            out_rel = f"atmo/{rel}"
            atmo_rels.append(out_rel)
            tasks.append((src, sounds_root / out_rel, "32k", "22050", False))

        # 3. Presence Footsteps (MIT, up to 14 crisp mono variations per surface)
        grouped_pf: dict[str, list[tuple[str, Path]]] = {}
        for rel, src in sorted(pf_files):
            folder = rel.split("/")[0] if "/" in rel else "misc"
            grouped_pf.setdefault(folder, []).append((rel, src))

        used_folders = {f for folders in PF_SURFACES.values() for f in folders}
        for folder in sorted(used_folders):
            for rel, src in grouped_pf.get(folder, [])[:14]:
                out_rel = f"pf/{rel}"
                pf_by_folder.setdefault(folder, []).append(out_rel)
                tasks.append((src, sounds_root / out_rel, "1", "24000", True))

        # 4. Dynamic Surroundings + Immersive Weather + Armor Footsteps (MIT)
        # Cap large bird/seagull/whale/armor subfolders to keep size balanced while covering every sound type
        ds_sub_counts: dict[str, int] = {}
        for rel, src in sorted(ds_files):
            folder = "/".join(rel.split("/")[:2])
            if folder in ("ambient/birds", "ambient/seagulls", "ambient/whale", "ambient/owl"):
                stem_key = "".join(ch for ch in Path(rel).stem if not ch.isdigit())
                k = f"{folder}/{stem_key}"
                ds_sub_counts[k] = ds_sub_counts.get(k, 0) + 1
                if ds_sub_counts[k] > 4:
                    continue
            elif folder == "footsteps/armor":
                stem_key = "".join(ch for ch in Path(rel).stem if not ch.isdigit())
                k = f"{folder}/{stem_key}"
                ds_sub_counts[k] = ds_sub_counts.get(k, 0) + 1
                if ds_sub_counts[k] > 4:
                    continue

            out_rel = f"ds/{rel}"
            ds_rels.append(out_rel)
            # Mono 22kHz q=0 keeps all 220+ DS biome, weather, wildlife & armor files crisp & compact
            tasks.append((src, sounds_root / out_rel, "0", "22050", True))

        print(f"[audio] Transcoding {len(tasks)} Ogg Vorbis files across {args.workers} workers...")
        total_bytes = 0
        fallback_copies = 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            for _, sz, fell_back in pool.map(transcode_ogg, tasks):
                total_bytes += sz
                if fell_back:
                    fallback_copies += 1
        if fallback_copies > 0:
            print(f"[audio] WARNING: {fallback_copies} files fell back to raw copy!", file=sys.stderr)

    sounds_json: dict[str, dict] = {}

    def register(event_name: str, matches: list[str], stream: bool) -> None:
        if not matches:
            raise RuntimeError(f"No audio files matched event '{event_name}'")
        sounds_json[event_name] = make_event(matches, stream)

    # --- 1. AmbientSounds (as.*) ---
    register("as.water.underwater", pick_matching(as_rels, "as/water/underwater.ogg"), True)
    register("as.water.underwater_deep", pick_matching(as_rels, "as/water/underwater-deep.ogg"), True)
    register("as.water.ocean", pick_matching(as_rels, "as/water/ocean.ogg"), True)
    register("as.water.beach", pick_matching(as_rels, "as/water/beach"), True)
    register("as.dimension.nether", pick_matching(as_rels, "as/suspense/nether.ogg"), True)
    register("as.dimension.end", pick_matching(as_rels, "as/suspense/end.ogg"), True)
    register("as.dimension.pale_garden", pick_matching(as_rels, "as/suspense/pale-garden.ogg"), True)
    register("as.cave.base", pick_matching(as_rels, "as/cave/cave", ("deep", "large", "lush", "sulfur", "water")), True)
    register("as.cave.deep", pick_matching(as_rels, "as/cave/cave-deep") + pick_matching(as_rels, "as/cave/cave-large"), True)
    register("as.cave.lush", pick_matching(as_rels, "as/cave/cave-lush"), True)
    register("as.cave.deep_dark", pick_matching(as_rels, "as/cave/deep-dark"), True)
    register("as.cave.underworld", pick_matching(as_rels, "as/cave/underworld"), True)
    register("as.cave.water", pick_matching(as_rels, "as/cave/cave-water"), False)
    register("as.animals.birds", pick_matching(as_rels, "as/animals/bird/bird-ambience", ("jungle", "spooky", "warm", "huge")), True)
    register("as.animals.birds_jungle", pick_matching(as_rels, "as/animals/bird/bird-ambience-jungle", ("night",)), True)
    register("as.animals.birds_jungle_night", pick_matching(as_rels, "as/animals/bird/bird-ambience-jungle-night"), True)
    register("as.animals.birds_oneshot", pick_matching(as_rels, "as/animals/bird/bird-ambience-warm"), False)
    register("as.animals.crickets_night", pick_matching(as_rels, "as/animals/cricket/cricket-night"), True)
    register("as.animals.crickets_swamp", pick_matching(as_rels, "as/animals/cricket/cricket-swamp"), True)
    register("as.animals.cicadas_desert", pick_matching(as_rels, "as/animals/cicadas/cicadas-desert"), True)
    register("as.animals.cicadas_mushroom", pick_matching(as_rels, "as/animals/cicadas/cicadas-mushroom"), True)
    register("as.animals.cricket", pick_matching(as_rels, "as/animals/cricket/cricket", ("night", "swamp", "jungle", "warm")), False)
    register("as.animals.owl", pick_matching(as_rels, "as/animals/owl/"), False)
    register("as.animals.wolf", pick_matching(as_rels, "as/animals/wolf/"), False)
    register("as.animals.crow", pick_matching(as_rels, "as/animals/crow/"), False)
    register("as.animals.dove", pick_matching(as_rels, "as/animals/dove/"), False)
    register("as.animals.frog", pick_matching(as_rels, "as/animals/frog/"), False)
    register("as.animals.seagull", pick_matching(as_rels, "as/animals/seagull/"), False)
    register("as.animals.whale", pick_matching(as_rels, "as/animals/whale/"), False)
    register("as.wind.heavy", pick_matching(as_rels, "as/wind/heavy-wind"), True)
    register("as.wind.howling", pick_matching(as_rels, "as/wind/howling-wind"), True)
    register("as.wind.mesa", pick_matching(as_rels, "as/wind/mesa"), True)
    register("as.wind.light", pick_matching(as_rels, "as/wind/light-wind") + pick_matching(as_rels, "as/wind/wind-in-leaves"), True)
    register("as.weather.rain", pick_matching(as_rels, "as/weather/rain"), True)
    register("as.weather.storm", pick_matching(as_rels, "as/weather/storm"), True)

    # --- 2. Atmosfera (atmo.*) ---
    register("atmo.cave.drips", pick_matching(atmo_rels, "atmo/cave/cave_water_drips"), True)
    register("atmo.cave.distant_drips", pick_matching(atmo_rels, "atmo/cave/cave_distant_drips"), True)
    register("atmo.common.day_crickets", pick_matching(atmo_rels, "atmo/common/day_crickets"), True)
    register("atmo.common.night_crickets", pick_matching(atmo_rels, "atmo/common/night_crickets"), True)
    register("atmo.wind.surface", pick_matching(atmo_rels, "atmo/common/surface_wind_howls"), True)
    register("atmo.wind.rumble", pick_matching(atmo_rels, "atmo/wind/wind_rumble"), True)
    register("atmo.desert.wind", pick_matching(atmo_rels, "atmo/desert/"), True)
    register("atmo.forest.day", pick_matching(atmo_rels, "atmo/forest/forest_day_") + pick_matching(atmo_rels, "atmo/forest/forest_wind_"), True)
    register("atmo.forest.night", pick_matching(atmo_rels, "atmo/forest/forest_night_"), True)
    register("atmo.grass.rustle", pick_matching(atmo_rels, "atmo/grass/"), True)
    register("atmo.leaves.rustle", pick_matching(atmo_rels, "atmo/leaves/"), True)
    register("atmo.grassland.day", pick_matching(atmo_rels, "atmo/grassland/grassland_day_"), True)
    register("atmo.grassland.night", pick_matching(atmo_rels, "atmo/grassland/grassland_night_"), True)
    register("atmo.rainforest.day", pick_matching(atmo_rels, "atmo/rainforest/rainforest_day_"), True)
    register("atmo.rainforest.night", pick_matching(atmo_rels, "atmo/rainforest/rainforest_night_"), True)
    register("atmo.shore.waves", pick_matching(atmo_rels, "atmo/shore/"), True)
    register("atmo.swamp.day", pick_matching(atmo_rels, "atmo/swamp/swamp_day_") + pick_matching(atmo_rels, "atmo/swamp/swamp_frogs"), True)
    register("atmo.swamp.night", pick_matching(atmo_rels, "atmo/swamp/swamp_night_"), True)
    register("atmo.water.ripples", pick_matching(atmo_rels, "atmo/waterbody/waterbody_ripples"), True)
    register("atmo.water.river", pick_matching(atmo_rels, "atmo/waterbody/waterbody_river"), True)

    # --- 3. Presence Footsteps + Armor Clanks (pf.*) ---
    for surface, folders in PF_SURFACES.items():
        collected: list[str] = []
        for f in folders:
            collected.extend(pf_by_folder.get(f, []))
        register(f"pf.{surface}", collected, False)
    register("pf.armor.light", pick_matching(ds_rels, "ds/footsteps/armor/light_"), False)
    register("pf.armor.medium", pick_matching(ds_rels, "ds/footsteps/armor/medium_"), False)
    register("pf.armor.heavy", pick_matching(ds_rels, "ds/footsteps/armor/heavy_walk") + pick_matching(ds_rels, "ds/footsteps/armor/heavy_foot"), False)
    register("pf.armor.crystal", pick_matching(ds_rels, "ds/footsteps/armor/crystal_walk") + pick_matching(ds_rels, "ds/footsteps/armor/crystal_foot"), False)

    # --- 4. Dynamic Surroundings (ds.*) ---
    for name, fname in (
        ("ds.outside.forest", "forest.ogg"),
        ("ds.outside.deep_forest", "deep_forest.ogg"),
        ("ds.outside.plains", "plains.ogg"),
        ("ds.outside.jungle", "jungle.ogg"),
        ("ds.outside.bog", "bog.ogg"),
        ("ds.outside.savanna_day", "savanna_day.ogg"),
        ("ds.outside.savanna_night", "savanna_night.ogg"),
        ("ds.outside.ocean", "ocean.ogg"),
        ("ds.outside.beach", "beach.ogg"),
        ("ds.outside.river", "river.ogg"),
        ("ds.outside.arctic_wind", "arctic_wind.ogg"),
        ("ds.outside.desert_wind", "desert_wind.ogg"),
        ("ds.outside.wind", "wind.ogg"),
        ("ds.outside.crickets", "crickets.ogg"),
        ("ds.outside.deep_crickets", "deep_crickets.ogg"),
    ):
        register(name, pick_matching(ds_rels, f"ds/ambient/outside/{fname}"), True)
    register("ds.underground.ambient", pick_matching(ds_rels, "ds/ambient/underground/ambient.ogg"), True)
    register("ds.dimension.nether", pick_matching(ds_rels, "ds/ambient/dimension/nether.ogg"), True)
    register("ds.dimension.end", pick_matching(ds_rels, "ds/ambient/end/end.ogg"), True)
    register("ds.underwater.ocean", pick_matching(ds_rels, "ds/ambient/underwater/ocean.ogg"), True)
    register("ds.underwater.deepocean", pick_matching(ds_rels, "ds/ambient/underwater/deepocean.ogg"), True)
    register("ds.underwater.river", pick_matching(ds_rels, "ds/ambient/underwater/river.ogg"), True)
    register("ds.underwater.water", pick_matching(ds_rels, "ds/ambient/underwater/water.ogg"), True)
    register("ds.stream.waterfall", pick_matching(ds_rels, "ds/ambient/stream/waterfall"), True)

    register("ds.birds.eagle", pick_matching(ds_rels, "ds/ambient/birds/bald_eagle") + pick_matching(ds_rels, "ds/ambient/birds/red_shouldered_hawk"), False)
    register("ds.birds.loon", pick_matching(ds_rels, "ds/ambient/birds/loon"), False)
    register("ds.birds.nightingale", pick_matching(ds_rels, "ds/ambient/birds/nightingale"), False)
    register("ds.birds.woodpecker", pick_matching(ds_rels, "ds/ambient/birds/woodpecker"), False)
    register("ds.birds.songbird", pick_matching(ds_rels, "ds/ambient/birds/bird") + pick_matching(ds_rels, "ds/ambient/birds/turtledove"), False)
    register("ds.birds.crow", pick_matching(ds_rels, "ds/ambient/birds/crow"), False)
    register("ds.animals.bullfrog", pick_matching(ds_rels, "ds/ambient/frog/"), False)
    register("ds.animals.coyote", pick_matching(ds_rels, "ds/ambient/coyote/"), False)
    register("ds.animals.wolf", pick_matching(ds_rels, "ds/ambient/wolf/"), False)
    register("ds.animals.owl", pick_matching(ds_rels, "ds/ambient/owl/"), False)
    register("ds.animals.whale", pick_matching(ds_rels, "ds/ambient/whale/"), False)
    register("ds.animals.seagull", pick_matching(ds_rels, "ds/ambient/seagulls/"), False)
    register("ds.village.rooster", pick_matching(ds_rels, "ds/ambient/village/rooster"), False)
    register("ds.village.dog", pick_matching(ds_rels, "ds/ambient/village/dogbark"), False)
    register("ds.village.anvil", pick_matching(ds_rels, "ds/ambient/village/anvil"), False)
    register("ds.underground.slide", pick_matching(ds_rels, "ds/ambient/underground/bigslide") + pick_matching(ds_rels, "ds/ambient/underground/smallslide"), False)
    register("ds.underground.droplet", pick_matching(ds_rels, "ds/ambient/droplets/"), False)
    register("ds.misc.ice_crack", pick_matching(ds_rels, "ds/ambient/ice/"), False)
    register("ds.misc.soulsand", pick_matching(ds_rels, "ds/ambient/soulsand/"), False)

    # --- 5. Immersive Weather (iw.*, 36-file surface-aware weather bank) ---
    register("iw.rain.calm", pick_matching(ds_rels, "ds/ambient/weather/rain_calm"), True)
    register("iw.rain.medium", pick_matching(ds_rels, "ds/ambient/weather/rain_medium"), True)
    register("iw.rain.leaves", pick_matching(ds_rels, "ds/ambient/weather/rain_leaves"), True)
    register("iw.rain.glass", pick_matching(ds_rels, "ds/ambient/weather/rain_glass"), True)
    register("iw.rain.metal", pick_matching(ds_rels, "ds/ambient/weather/rain_metal"), True)
    register("iw.rain.water", pick_matching(ds_rels, "ds/ambient/weather/rain_water"), True)
    register("iw.dust", pick_matching(ds_rels, "ds/ambient/weather/dust"), True)
    register("iw.thunder", pick_matching(ds_rels, "ds/ambient/weather/thunder"), False)

    sounds_json_path = assets_root / "sounds.json"
    sounds_json_path.write_text(json.dumps(sounds_json, indent=2) + "\n", encoding="utf-8")

    verified_refs = 0
    for ev, body in sounds_json.items():
        for item in body["sounds"]:
            name = item["name"] if isinstance(item, dict) else item
            rel_ogg = name.split(":", 1)[1] + ".ogg"
            p = sounds_root / rel_ogg
            if not p.is_file() or p.stat().st_size == 0:
                raise RuntimeError(f"Missing sound file for {ev}: {p}")
            verified_refs += 1

    print(
        f"[audio] Done! Bundled {len(tasks)} .ogg files ({total_bytes / (1024 * 1024):.2f} MB), "
        f"{len(sounds_json)} sound events ({verified_refs} verified refs) -> {assets_root}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
