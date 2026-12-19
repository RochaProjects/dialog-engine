#!/usr/bin/env python3
"""Merge the drawn dialogs' pack assets into the main Java bundle.

Owner decision (2026-12-19): dialog textures ride the main Java
resource pack sent on join, one download cycle; opening a dialog
sends no second pack. This script takes the published bundle zip
(aura-kingdoms-npc-1.21.10.zip from the GitLab archive) and folds
every drawn dialog's pack/ folder into it exactly the way
DrawnPack.build combines them (font providers and language keys
union, anything else last copy wins), merging the overlay entries
into pack.mcmeta. It refuses to overwrite a bundle file whose
content differs, so a namespace collision fails loudly instead of
breaking NPC/menu/item assets.

Usage:
  merge_dialog_into_bundle.py <bundle.zip> <drawn-root> <out.zip>

drawn-root is the folder holding <namespace>/<dialog>/pack, e.g.
src/main/resources/drawn. Prints size, SHA-1 and SHA-256 of the
result for .versions.json / AssetVersionManifest.
"""
import hashlib
import json
import os
import re
import sys
import zipfile

FONT = re.compile(r"assets/[^/]+/font/[^/]+\.json$")
LANG = re.compile(r"assets/[^/]+/lang/[^/]+\.json$")


def combine(name, had, mine):
    """DrawnPack.combine: fonts/lang union, else the last copy."""
    if had == mine or not name.endswith(".json"):
        return mine
    try:
        a = json.loads(had)
        b = json.loads(mine)
    except ValueError:
        return mine
    if FONT.match(name) and "providers" in a and "providers" in b:
        for provider in b["providers"]:
            if provider not in a["providers"]:
                a["providers"].append(provider)
        return json.dumps(a, separators=(",", ":")).encode()
    if LANG.match(name):
        for key, value in b.items():
            a.setdefault(key, value)
        return json.dumps(a, separators=(",", ":"),
                          ensure_ascii=False).encode()
    return mine


def dialog_files(drawn_root):
    """Merged pack files of every drawn dialog, DrawnPack order."""
    files = {}
    overlays = []
    for namespace in sorted(os.listdir(drawn_root)):
        ns_dir = os.path.join(drawn_root, namespace)
        if not os.path.isdir(ns_dir):
            continue
        for dialog in sorted(os.listdir(ns_dir)):
            pack = os.path.join(ns_dir, dialog, "pack")
            if not os.path.isdir(pack):
                continue
            for dirpath, _dirs, names in os.walk(pack):
                for filename in sorted(names):
                    path = os.path.join(dirpath, filename)
                    name = os.path.relpath(path, pack).replace(os.sep, "/")
                    data = open(path, "rb").read()
                    if name == "pack.mcmeta":
                        meta = json.loads(data)
                        for entry in meta.get("overlays", {}).get(
                                "entries", []):
                            if entry not in overlays:
                                overlays.append(entry)
                        continue
                    if name == "pack.png":
                        continue
                    if name in files:
                        data = combine(name, files[name], data)
                    files[name] = data
    return files, overlays


def main():
    bundle_path, drawn_root, out_path = sys.argv[1:4]
    dialog, overlays = dialog_files(drawn_root)
    if not dialog:
        sys.exit("no dialog pack files under " + drawn_root)
    with zipfile.ZipFile(bundle_path) as bundle:
        entries = [(info, bundle.read(info.filename))
                   for info in bundle.infolist()]
    existing = {info.filename: data for info, data in entries}
    collisions = [name for name, data in dialog.items()
                  if name in existing and existing[name] != data]
    if collisions:
        sys.exit("refusing to overwrite bundle files: "
                 + ", ".join(sorted(collisions)))
    meta = json.loads(existing["pack.mcmeta"])
    entries_overlay = meta.setdefault("overlays", {}).setdefault(
        "entries", [])
    for entry in overlays:
        if entry not in entries_overlay:
            entries_overlay.append(entry)
    merged_meta = json.dumps(meta, indent=2).encode() + b"\n"
    added = {name: data for name, data in dialog.items()
             if name not in existing}
    with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as out:
        for info, data in entries:
            if info.filename == "pack.mcmeta":
                data = merged_meta
            out.writestr(info, data)
        for name in sorted(added):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            out.writestr(info, added[name])
    blob = open(out_path, "rb").read()
    print(f"dialog files merged: {len(dialog)} "
          f"({len(added)} new, {len(dialog) - len(added)} already there)")
    print(f"overlays: {[e['directory'] for e in entries_overlay]}")
    print(f"size: {len(blob)} bytes")
    print(f"sha1: {hashlib.sha1(blob).hexdigest()}")
    print(f"sha256: {hashlib.sha256(blob).hexdigest()}")


if __name__ == "__main__":
    main()
