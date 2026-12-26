#!/usr/bin/env python3
"""
Fetches and compresses open-licensed audio assets from pinned commits of:
  1. CreativeMD/AmbientSounds (LGPL-3.0)
  2. Leclowndu93150/Atmosfera (Apache-2.0, ambient/* only; music OST excluded)
  3. PaintNinja/Presence-Footsteps-Forge (MIT)

Re-encodes long ambient loops with ffmpeg libvorbis so the full bundled sound pack
stays compact (~20-26 MB raw -> ~45-58 MB per universal multi-loader JAR) and generates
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
}

# Surface folders extracted from Presence Footsteps (capped per folder to keep JAR crisp & balanced)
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


def download_and_extract(repo_key: str, staging_dir: Path) -> list[tuple[str, Path]]:
    cfg = REPOS[repo_key]
    url = cfg["url"]
    marker = cfg["marker"]
    print(f"[audio] Downloading {repo_key} from pinned archive...")
    req = urllib.request.Request(url, headers={"User-Agent": "UnboundSoundPhysics-Builder/2.0"})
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


def transcode_ogg(task: tuple[Path, Path, str, str, bool]) -> tuple[str, int]:
    src, dst, bitrate, sample_rate, force_mono = task
    dst.parent.mkdir(parents=True, exist_ok=True)
    # Short Presence Footsteps clips already tiny (< 10 KB): copy directly to preserve crisp transients
    if force_mono and src.stat().st_size <= 10_240:
        shutil.copy2(src, dst)
        return (str(dst), dst.stat().st_size)
    cmd = [
        "ffmpeg", "-y", "-v", "error",
        "-i", str(src),
        "-vn", "-map_metadata", "-1",
        "-c:a", "libvorbis",
        "-ar", sample_rate,
        "-b:a", bitrate,
    ]
    if force_mono:
        cmd.extend(["-ac", "1"])
    cmd.append(str(dst))
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0 or not dst.is_file() or dst.stat().st_size == 0:
        # Fallback to direct copy if ffmpeg fails on an unusual header
        shutil.copy2(src, dst)
    return (str(dst), dst.stat().st_size)


def pick_matching(files: list[str], prefix: str, exclude_substr: tuple[str, ...] = ()) -> list[str]:
    out = []
    for f in sorted(files):
        if f.startswith(prefix) and not any(ex in f for ex in exclude_substr):
            out.append(f)
    return out


def to_sound_id(rel_under_sounds: str) -> str:
    stem = rel_under_sounds[:-4] if rel_under_sounds.endswith(".ogg") else rel_under_sounds
    return f"{MOD_ID}:{stem}"


def make_event(sound_rels: list[str], stream: bool) -> dict:
    entries = []
    for rel in sound_rels:
        if stream:
            entries.append({"name": to_sound_id(rel), "stream": True})
        else:
            entries.append(to_sound_id(rel))
    return {"sounds": entries}


def main() -> int:
    parser = argparse.ArgumentParser(description="Fetch and compress open-licensed Vorbis audio pack.")
    parser.add_argument("--out", type=Path, default=Path("build/generated-audio"))
    parser.add_argument("--ambient-bitrate", default="32k")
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
    pf_by_folder: dict[str, list[str]] = {}

    with tempfile.TemporaryDirectory(prefix="usp-audio-") as tmp:
        tmp_dir = Path(tmp)
        as_files = download_and_extract("ambientsounds", tmp_dir)
        atmo_files = download_and_extract("atmosfera", tmp_dir)
        pf_files = download_and_extract("presencefootsteps", tmp_dir)

        for rel, src in as_files:
            # Keep mono for spatial 3D wildlife one-shots (required by OpenAL 3D spatialization + EFX!)
            is_oneshot = any(rel.startswith(p) for p in (
                "animals/owl/", "animals/wolf/", "animals/crow/", "animals/dove/",
                "animals/frog/", "animals/seagull/", "animals/whale/", "cave/cave-water"
            ))
            out_rel = f"as/{rel}"
            as_rels.append(out_rel)
            tasks.append((src, sounds_root / out_rel, args.ambient_bitrate, "24000", is_oneshot))

        for rel, src in atmo_files:
            out_rel = f"atmo/{rel}"
            atmo_rels.append(out_rel)
            tasks.append((src, sounds_root / out_rel, args.ambient_bitrate, "24000", False))

        # Group Presence Footsteps by folder and take up to 16 crisp variations per folder (plenty of variety, compact size)
        grouped_pf: dict[str, list[tuple[str, Path]]] = {}
        for rel, src in sorted(pf_files):
            folder = rel.split("/")[0] if "/" in rel else "misc"
            grouped_pf.setdefault(folder, []).append((rel, src))

        used_folders = {f for folders in PF_SURFACES.values() for f in folders}
        for folder in sorted(used_folders):
            items = grouped_pf.get(folder, [])[:16]
            for rel, src in items:
                out_rel = f"pf/{rel}"
                pf_by_folder.setdefault(folder, []).append(out_rel)
                # Force mono so footsteps get full OpenAL 3D spatialization + 4-bus EFX reverb!
                tasks.append((src, sounds_root / out_rel, "48k", "32000", True))

        print(f"[audio] Transcoding {len(tasks)} Ogg Vorbis files across {args.workers} workers...")
        total_bytes = 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            for _, sz in pool.map(transcode_ogg, tasks):
                total_bytes += sz

    # Build sounds.json mapping EVERY event used by AmbientSoundscapeEngine & PresenceFootstepEngine
    sounds_json: dict[str, dict] = {}

    def register(event_name: str, matches: list[str], stream: bool) -> None:
        if not matches:
            raise RuntimeError(f"No audio files matched event '{event_name}'")
        sounds_json[event_name] = make_event(matches, stream)

    # AmbientSounds events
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

    # Atmosfera events
    register("atmo.cave.drips", pick_matching(atmo_rels, "atmo/cave/cave_water_drips"), True)
    register("atmo.cave.distant_drips", pick_matching(atmo_rels, "atmo/cave/cave_distant_drips"), True)
    register("atmo.common.night_crickets", pick_matching(atmo_rels, "atmo/common/night_crickets"), True)
    register("atmo.wind.surface", pick_matching(atmo_rels, "atmo/common/surface_wind_howls"), True)
    register("atmo.wind.rumble", pick_matching(atmo_rels, "atmo/wind/wind_rumble"), True)
    register("atmo.desert.wind", pick_matching(atmo_rels, "atmo/desert/"), True)
    register("atmo.forest.day", pick_matching(atmo_rels, "atmo/forest/forest_day_") + pick_matching(atmo_rels, "atmo/forest/forest_wind_"), True)
    register("atmo.forest.night", pick_matching(atmo_rels, "atmo/forest/forest_night_"), True)
    register("atmo.grassland.day", pick_matching(atmo_rels, "atmo/grassland/grassland_day_"), True)
    register("atmo.rainforest.day", pick_matching(atmo_rels, "atmo/rainforest/rainforest_day_"), True)
    register("atmo.rainforest.night", pick_matching(atmo_rels, "atmo/rainforest/rainforest_night_"), True)
    register("atmo.shore.waves", pick_matching(atmo_rels, "atmo/shore/"), True)
    register("atmo.swamp.day", pick_matching(atmo_rels, "atmo/swamp/swamp_day_") + pick_matching(atmo_rels, "atmo/swamp/swamp_frogs"), True)
    register("atmo.swamp.night", pick_matching(atmo_rels, "atmo/swamp/swamp_night_"), True)
    register("atmo.water.ripples", pick_matching(atmo_rels, "atmo/waterbody/waterbody_ripples"), True)
    register("atmo.water.river", pick_matching(atmo_rels, "atmo/waterbody/waterbody_river"), True)

    # Presence Footsteps events (all mono 3D non-streaming)
    for surface, folders in PF_SURFACES.items():
        collected: list[str] = []
        for f in folders:
            collected.extend(pf_by_folder.get(f, []))
        register(f"pf.{surface}", collected, False)

    sounds_json_path = assets_root / "sounds.json"
    sounds_json_path.write_text(json.dumps(sounds_json, indent=2) + "\n", encoding="utf-8")

    # Verify every sound reference exists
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
