#!/usr/bin/env python3
"""Release and QA checks with Python and Android SDK Build Tools 35.0.0.

Use --unsigned only for the pre-signing APK on the builder. The default
requires a valid APK signature. Neither mode opens a keystore or signs files.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
from zipfile import ZipFile, ZIP_STORED


def require(condition, message):
    # Do not silently disable release checks under PYTHONOPTIMIZE.
    if not condition:
        raise SystemExit(f"APK check failed: {message}")


ELF_MACHINE = {"arm64-v8a": 183, "x86_64": 62}
LAN_PERMISSIONS = {"INTERNET", "ACCESS_WIFI_STATE", "CHANGE_WIFI_MULTICAST_STATE"}


def check_manifest(tools, artifact, qa, abi):
    manifest = subprocess.check_output([tools / "aapt", "dump", "badging", artifact], text=True)
    package = "dev.riichi.table.qa" if qa else "dev.riichi.table"
    for entry in (f"package: name='{package}'",
                  "versionCode='15'", "versionName='1.0'",
                  "launchable-activity: name='dev.riichi.table.MainActivity'",
                  "sdkVersion:'26'", "targetSdkVersion:'35'"):
        require(entry in manifest, f"missing {entry}")
    permissions = set(re.findall(r"^uses-permission[^:]*: name='android\.permission\.(\w+)'",
                                 manifest, re.MULTILINE))
    require(permissions == LAN_PERMISSIONS, f"unexpected platform permissions: {sorted(permissions)}")
    require(("application-debuggable" in manifest) == qa, "incorrect debuggable flag")
    require(re.search(rf"^native-code:\s*'{re.escape(abi)}'\s*$", manifest, re.MULTILINE),
            f"expected {abi} only")
    tree = subprocess.check_output(
        [tools / "aapt", "dump", "xmltree", artifact, "AndroidManifest.xml"], text=True)
    require(re.search(r"android:allowBackup\([^)]*\)=\(type 0x12\)0x0+\b", tree),
            "allowBackup must be explicitly false")
    require(not re.search(r"\bE: instrumentation\b", tree), "instrumentation in app")
    print(manifest.splitlines()[0])


JNI = {
    "librules.so": ("Rules_request", "MatchRules_createTable", "MatchRules_requestTable",
                    "MatchRules_releaseTable"),
    "libplayer.so": ("Player_init", "Player_decide", "Player_configureGemm", "Player_close"),
    "libtable.so": ("TableNative_create", "TableNative_animate", "TableNative_draw",
                    "TableNative_backend", "TableNative_destroy"),
}


def check_native(apk, names, abi):
    native = {name for name in names if name.endswith(".so")}
    for lib in JNI:
        require(f"lib/{abi}/{lib}" in native, f"missing {lib}")
    for name in sorted(native):
        require(re.fullmatch(rf"lib/{re.escape(abi)}/[^/]+\.so", name), f"wrong ABI or path: {name}")
        require(apk.getinfo(name).compress_type == ZIP_STORED, f"compressed library: {name}")
        binary = apk.read(name)
        require(len(binary) >= 64 and binary[:6] == b"\x7fELF\x02\x01"
                and struct.unpack_from("<HH", binary, 16) == (3, ELF_MACHINE[abi]),
                f"expected {abi} ELF shared object: {name}")
        offset = struct.unpack_from("<Q", binary, 32)[0]
        stride, count = struct.unpack_from("<HH", binary, 54)
        require(stride >= 56 and offset + count * stride <= len(binary), f"invalid ELF headers: {name}")
        alignments = []
        for i in range(count):
            kind, _, pos, addr, _, size, memsize, align = struct.unpack_from(
                "<IIQQQQQQ", binary, offset + i * stride)
            if kind != 1:  # PT_LOAD
                continue
            require(align >= 16384 and align & (align - 1) == 0 and (pos - addr) % align == 0,
                    f"invalid LOAD alignment {align} in {name}")
            require(size <= memsize and pos + size <= len(binary), f"invalid LOAD size: {name}")
            alignments.append(align)
        require(alignments, f"no LOAD segments: {name}")
        # A stripped library still needs its JNI entry names for runtime lookup.
        for method in JNI.get(Path(name).name, ()):
            symbol = ("Java_dev_riichi_table_" + method).encode("ascii")
            require(symbol + b"\0" in binary, f"missing JNI name {method} in {name}")
        print(name, "LOAD alignment", min(alignments))


def expected_sounds():
    # Independent release inventory. The APK checker also runs away from the
    # authoring tree, so neither the project TSV nor the generated bank is an input.
    stems = {"select_tile", "call_offer", "score_settle", "stick", "deal", "fan",
             "skip", "award", "seal", "mark", "leaf", "decide"}
    for stem, count in (("jade", 8), ("drop", 8), ("crisp", 8), ("soft", 8), ("join", 5),
                        ("draw", 5), ("reveal", 3), ("slam", 3), ("meld", 2)):
        stems.update(f"{stem}_{i}" for i in range(1, count + 1))
    readings = """
        menzen_tsumo riichi chankan rinshan haitei houtei haku hatsu chun jikaze bakaze
        wind_east wind_south wind_west wind_north double_east double_south double_west double_north
        tanyao iipeikou pinfu chanta ittsu sanshoku_doujun double_riichi sanshoku_doukou
        sankantsu toitoi sanankou shousangen honroutou chiitoitsu junchan honitsu
        ryanpeikou chinitsu ippatsu dora aka ura kita tenhou chiihou daisangen suuankou
        tsuuiisou ryuuiisou chinroutou kokushi shousuushii suukantsu chuuren junsei_chuuren
        suuankou_tanki kokushi_13 daisuushii aka2 aka3 mangan haneman baiman sanbaiman
        kazoe_yakuman yakuman double_yakuman triple_yakuman draw
    """.split()
    readings.extend(f"{kind}{n}" for kind in ("dora", "ura") for n in range(2, 10))
    for voice in ("f", "m"):
        stems.update(f"jp_{voice}_{seat}_{action}_{take}" for seat in range(4)
                     for action in ("chi", "pon", "kan", "reach", "ron", "tsumo") for take in range(2))
        stems.update(f"jp_{voice}_read_{key}" for key in readings)
    stems.update(f"jp_yaku_{actor}_{key}" for actor in range(8) for key in readings)
    require(len(stems) == 998, "invalid sound inventory")
    return {stem + ".wav" for stem in stems}


def check_wav(sound, name):
    rate = 24000 if name.startswith("jp_") else 48000
    require(len(sound) >= 44 and struct.unpack_from("<4sI4s", sound) == (b"RIFF", len(sound) - 8, b"WAVE"),
            f"invalid or incomplete RIFF/WAVE: {name}")
    # Check the actual bit depth and the entire declared data chunk. Checking
    # only a rounded sample width or frame count can hide partial PCM frames.
    offset = 12
    has_format = has_data = False
    while offset < len(sound):
        require(offset + 8 <= len(sound), f"incomplete WAV chunk header: {name}")
        chunk, size = struct.unpack_from("<4sI", sound, offset)
        begin = offset + 8
        offset = begin + size + (size & 1)
        require(offset <= len(sound), f"truncated WAV chunk: {name}")
        if chunk == b"fmt ":
            require(not has_format and size >= 16 and
                    struct.unpack_from("<HHIIHH", sound, begin) == (1, 1, rate, rate * 2, 2, 16),
                    f"expected {rate} Hz mono PCM16: {name}")
            has_format = True
        elif chunk == b"data":
            require(has_format and not has_data and size % 2 == 0, f"invalid WAV data: {name}")
            frames = size // 2
            require(70 * rate <= frames * 1000 <= 2500 * rate, f"duration outside 70–2500 ms: {name}")
            pcm = sound[begin:begin + size]
            require(pcm != pcm[:2] * frames, f"silent or constant WAV: {name}")
            has_data = True
    require(has_data, f"missing WAV data: {name}")


def check_sounds(apk, names):
    credits = "assets/licenses/table-sounds.txt"
    require(credits in names, "missing sound credits")
    bank = apk.read(credits)
    require(hashlib.sha256(bank).hexdigest() == "4f850a3a06a0ff7b63db9049ffdd61bd295b4949a9f1b4e9b668001bf49c7c9c",
            "original sound bank manifest changed")
    lines = bank.decode("utf-8").splitlines()
    for credit in ("CC0 1.0", "OpenAI Sound", "VOICEVOX:", "Qwen3-TTS"):
        require(any(credit in line for line in lines), f"missing sound credit: {credit}")
    for voice in ("女声", "男声"):
        for role in ("0", "1", "2", "3", "报役"):
            prefix = f"{voice} {role}  "
            entries = [line[len(prefix):] for line in lines if line.startswith(prefix)]
            fields = entries[0].split("  ") if len(entries) == 1 else []
            require(len(fields) == 3 and all(s.strip() and s == s.strip() for s in fields),
                    f"missing, malformed or duplicate voice credit: {voice} {role}")

    inventory = expected_sounds()
    expected = inventory.copy()
    pending = {}
    for line in lines:
        if not re.match(r"^[0-9A-Fa-f]{64}\b", line):
            continue
        match = re.fullmatch(r"([0-9a-f]{64})  ([a-z0-9_]+\.wav)", line)
        require(match, f"invalid sound checksum entry: {line}")
        digest, name = match.groups()
        require(digest not in pending, f"duplicate sound SHA-256: {name}")
        require(name in expected, f"unexpected or duplicate sound credit: {name}")
        expected.remove(name)
        pending[digest] = name
    require(not expected, f"missing sound checksums: {sorted(expected)}")

    # AAPT may abbreviate release paths. Match each resource by its content
    # exactly once and require direct access for SoundPool's file descriptors.
    extensions = (".wav", ".ogg", ".oga", ".opus", ".mp3", ".m4a", ".aac", ".flac", ".amr", ".mid", ".midi")
    for path in sorted(names):
        if not path.lower().endswith(extensions):
            continue
        require(path.startswith("res/") and path.endswith(".wav"), f"unexpected audio resource: {path}")
        require(apk.getinfo(path).compress_type == ZIP_STORED, f"compressed sound: {path}")
        sound = apk.read(path)
        name = pending.pop(hashlib.sha256(sound).hexdigest(), None)
        require(name, f"unlisted, modified or duplicate sound: {path}")
        if Path(path).name in inventory:
            require(Path(path).name == name, f"sound SHA-256 mismatch: {path}")
        check_wav(sound, name)
    require(not pending, f"missing sound resources: {sorted(pending.values())}")
    print("998 unique PCM16 sounds verified (62 effects, 96 calls, 8 character and 2 narrator banks of 84 readings)")


# Pinned to the delivered game/SHA256SUMS.txt, independent of the files in the APK.
BGM_SHA256 = {
    "audio/grove-attack.ogg": "541d3fe1e37996af9e280ed4d8430082a87e1e069937d02a311075cf14586c81",
    "audio/grove-normal.ogg": "27e5c28f28cd3185c8718dc98fc7b2f96d145992bdf7d1c5e2b04a809bfdbb6b",
    "audio/grove-riichi.ogg": "ac2738c5732baf0d270240c2c7f8b2d17e0eb9fb1e24420ca56992a5ad96cca3",
    "audio/moon-attack.ogg": "b1ddcfbd8369a09a826d4ea0f4316ba3f45eba2e12442659a0cfa90f6ecb1ef0",
    "audio/moon-normal.ogg": "e42022a2d306c1e7d0a67ead82b29a78e07d733712f9f50162e630acf6d147b5",
    "audio/moon-riichi.ogg": "9b7fabda117301ae6269a254e6530e74f310ebc09ef89466f6162b92a5916787",
    "audio/porch-normal.ogg": "f68068c3f074e9d14b645d3eb44baaaa0fafb4675aed1ece2e1c1fdbbd0e19fd",
    "audio/rain-attack.ogg": "14e9ff87f9b5bace19adf08013238a1eb7860da012f3771ff8d077e11c576f9a",
    "audio/rain-normal.ogg": "d2bf0bfab251e9f67512228575761cd6d7f8c52428414938fba525c7087a4606",
    "audio/rain-riichi.ogg": "cd48ec6cbf15b3df5a72372cccedc5ace8b172a24603a0e6a3534e7cfa331438",
    "audio/spark-attack.ogg": "e69bd49c1da1c85e50d654af6f653bb1c8d6163bf8e22d4dd01e74a8feabc7dd",
    "audio/spark-normal.ogg": "a01dfa450fdec0156fad45e7e82792741380caf86d73a45b9522e790bab4cff7",
    "audio/spark-riichi.ogg": "a653d1ef65b9de9a919e664be130f0ddc0091fecff8d0dbcc788bf8d63e758fc",
    "audio/tide-attack.ogg": "84bdb61d061d7212a1fe93a3da78a128bf3159dc321938053eedacebad110482",
    "audio/tide-normal.ogg": "5f2f2d74529e2fa43e11a0bbe1f99b1c00e4b08c33808343a012972ed5168471",
    "audio/tide-riichi.ogg": "d9aac90fbf4f2178e80726c718e31ecfc41dcfbf2b75f4e9c15188546f61e9d3",
}


def check_bgm(apk, names):
    prefix = "assets/bgm/"
    credits = "assets/licenses/table-bgm.txt"
    expected = {prefix + path for path in BGM_SHA256}
    require({p for p in names if p.startswith(prefix)} == expected | {prefix + "album.json"},
            "missing or unexpected BGM assets")
    require(credits in names and hashlib.sha256(apk.read(credits)).hexdigest() ==
            "e8471a78b2ee8f0d7b6e3e0d69f7a84cba94eff71ab80945206deadf28f13d3d", "missing or changed music credits")
    album = apk.read(prefix + "album.json")
    require(hashlib.sha256(album).hexdigest() == "53852a4b7774bdb8e98ca96094023be00eaa95ee9469af16b71d9eee8bb5a1a1",
            "changed BGM album")
    # Direct file descriptors depend on uncompressed entries. Bound the exact
    # footprint before reading tracks and check their sample clocks against the score.
    size = sum(apk.getinfo(path).file_size for path in expected)
    require(size == 30_289_377, f"unexpected BGM size: {size}")
    checked = set()
    for piece in json.loads(album)["pieces"]:
        frames = piece["frames"]
        for mode in ("normal", "riichi", "attack"):
            if mode not in piece:
                continue
            path = prefix + piece[mode]
            require(path in expected and path not in checked, f"invalid BGM reference: {path}")
            require(apk.getinfo(path).compress_type == ZIP_STORED, f"compressed BGM: {path}")
            track = apk.read(path)
            require(hashlib.sha256(track).hexdigest() == BGM_SHA256[piece[mode]], f"modified BGM: {path}")
            require(track.startswith(b"OggS\x00\x02") and track[28:35] == b"\x01vorbis"
                    and struct.unpack_from("<IBI", track, 35) == (0, 2, 48000),
                    f"expected 48 kHz stereo Ogg Vorbis: {path}")
            last = track.rfind(b"OggS")
            require(last > 0 and track[last + 5] & 4 and struct.unpack_from("<Q", track, last + 6)[0] == frames
                    and b"LOOPSTART=0" in track[:1024] and f"LOOPLENGTH={frames}".encode() in track[:1024],
                    f"loop length mismatch: {path}")
            checked.add(path)
    require(checked == expected and len(checked) == 16, "incomplete BGM inventory")
    print(f"16 uncompressed 48 kHz stereo Vorbis tracks verified ({size} bytes), album, loops and credits OK")
    return checked


def check_assets(apk, names):
    for item in ("miai/NOTICE.txt", "miai/MIKIRI-LICENSE.txt", "licenses/riichienv.txt",
                 "licenses/riichienv-notices.txt", "licenses/riichi-mahjong-tiles.txt",
                 "licenses/barlow-condensed.txt", "licenses/ma-shan-zheng.txt",
                 "licenses/noto-sans-sc.txt", "licenses/noto-serif-sc.txt", "licenses/stb-vorbis.txt"):
        require(apk.read("assets/" + item).strip(), f"empty {item}")
    atlas = apk.read("assets/atlas.png")
    require(atlas.startswith(b"\x89PNG\r\n\x1a\n") and len(atlas) >= 24
            and struct.unpack_from(">II", atlas, 16) == (2048, 3072), "unexpected table atlas")
    require(b"Miai Mahjong by nanomena" in apk.read("assets/miai/NOTICE.txt"), "missing Miai credit")
    require(apk.getinfo("assets/miai/riichi-4p-2613.safetensors").compress_type == ZIP_STORED,
            "compressed model")
    for path, digest in {
        "riichi-4p-2613.safetensors": "18fcb4e40aab77cb4d652614c27719f87ad446c97b5a6a218fa3cb1c30ef6a69",
        "mikiri.json": "7ddfeddcaea83c9843156706a66daade9a5738d6dc29e87ae626b3480c0a3871",
        "MODEL-LICENSE.txt": "b11e4bdff0567412fb02aa0825bf3b4ffed9e3bde3f2703544c394a20b8e2f3b",
    }.items():
        actual = hashlib.sha256()
        with apk.open("assets/miai/" + path) as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                actual.update(chunk)
        require(actual.hexdigest() == digest, f"SHA-256 mismatch: {path}")

    music = check_bgm(apk, names)
    check_sounds(apk, names - music)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--abi", choices=ELF_MACHINE, default="arm64-v8a", help="expected JNI architecture")
    variant = parser.add_mutually_exclusive_group()
    variant.add_argument("--unsigned", action="store_true", help="pre-signing release build only")
    variant.add_argument("--qa", action="store_true", help="signed QA app, excluding the test driver")
    args = parser.parse_args()
    artifact = args.apk.resolve(strict=True)
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    tools = sdk / "build-tools/35.0.0"
    if not args.unsigned:
        subprocess.run([tools / "apksigner", "verify", artifact], check=True)
    subprocess.run([tools / "zipalign", "-c", "-P", "16", "4", artifact], check=True)
    check_manifest(tools, artifact, args.qa, args.abi)
    with ZipFile(artifact) as apk:
        names = set(apk.namelist())
        require(len(names) == len(apk.infolist()), "duplicate ZIP entries")
        require(apk.testzip() is None, "archive CRC mismatch")
        require({"classes.dex", "resources.arsc", "AndroidManifest.xml"} <= names, "incomplete app")
        for name in names:
            require(not name.lower().endswith((".jks", ".keystore", ".p12", ".pem", ".key", ".db",
                                               ".db-wal", ".db-shm", ".sqlite", ".sqlite3", ".jsonl")),
                    f"private file in APK: {name}")
        check_native(apk, names, args.abi)
        check_assets(apk, names)
    status = "unsigned release (signature not checked)" if args.unsigned else "APK signature verified"
    print(f"Model, sounds, JNI, ZIP alignment and LAN permissions OK; {status}")


if __name__ == "__main__":
    main()
