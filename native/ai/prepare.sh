#!/usr/bin/env bash
# Run from any directory. Optional MIAI_CACHE points at pre-downloaded release files.
set -euo pipefail
assets=${1:?usage: prepare.sh path/to/assets/miai}
mkdir -p "$assets"
src="$(dirname "$0")/upstream"
commit=5437f90729039208f87f6202024e7c02d82fdf59
if [[ ! -d "$src" ]]; then
    git clone --depth=1 --branch=v2613 https://github.com/nanomena/mikiri.git "$src"
fi
test "$(git -C "$src" rev-parse HEAD)" = "$commit"
git -C "$src" diff --quiet HEAD --
fetch() {
    local file=$1 sha=$2 path="$assets/$1"
    if [[ -f "$path" ]] && echo "$sha  $path" | sha256sum --check --status; then return; fi
    if [[ -n "${MIAI_CACHE:-}" && -f "$MIAI_CACHE/$file" ]]; then
        cp "$MIAI_CACHE/$file" "$path.part"
    else
        curl -fsSL --retry 3 "https://github.com/nanomena/mikiri/releases/download/v2613/$file" -o "$path.part"
    fi
    echo "$sha  $path.part" | sha256sum --check
    mv "$path.part" "$path"
}
fetch MODEL-LICENSE.txt b11e4bdff0567412fb02aa0825bf3b4ffed9e3bde3f2703544c394a20b8e2f3b
fetch riichi-4p-2613.safetensors 18fcb4e40aab77cb4d652614c27719f87ad446c97b5a6a218fa3cb1c30ef6a69
cp "$src/LICENSE" "$assets/MIKIRI-LICENSE.txt"
cp "$src/mikiri.json" "$assets/"
printf '%s\n' 'Miai Mahjong by nanomena' 'https://riichi.miai.moe/' 'Mikiri v2613 • riichi-4p-2613.safetensors' > "$assets/NOTICE.txt"
