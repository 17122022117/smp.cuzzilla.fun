#!/usr/bin/env python3
"""Apply the SMP lockdown on top of a CLEAN upstream webcraft checkout (client/build.sh resets it first).

1. Copy client/overlay/ into the tree (our own new files).
2. Anchored text edits to webcraft-owned files: each edit must match its anchor EXACTLY ONCE, or we stop.
   When upstream changes an anchor, this fails loudly; see client/UPSTREAM.md.
3. Edits to Mojang-class patches (patches/port263/*.json): we generate the patched source, edit it by anchor,
   and recompute the edit list + manifest sha256 with webcraft's own tooling (scripts/source_edits.py).

Usage: apply_smp.py <webcraft-build dir>
"""
import hashlib
import json
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SMP = "net.minecraft.client.web.smp.SmpLock"

# (file relative to repo, anchor, replacement). Replacement must contain the marker "SmpLock" so re-runs are detectable.
EDITS = [
    # --- boot: install the lock before any webcraft feature installs itself
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tWebProfile.install();\n\t\t\tWebRelayAuth.restore();\n\t\t\tWebPacks.install();\n",
     f"\t\t\t{SMP}.install();\n\t\t\tWebProfile.install();\n\t\t\tWebRelayAuth.restore();\n\t\t\tWebPacks.install();\n"),
    # --- no integrated (singleplayer) server worker
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tensureWorkerStarted();\n\t\tWebSaves.prefetchRestore();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tensureWorkerStarted();\n\t\t}}\n\t\tWebSaves.prefetchRestore();\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tnet.minecraft.client.Minecraft.workerWorldHost = WebWorkerLifecycle.HOST;\n\t\tensureWorkerStarted();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tnet.minecraft.client.Minecraft.workerWorldHost = WebWorkerLifecycle.HOST;\n"
     "\t\t\tensureWorkerStarted();\n\t\t}\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "if ((++savesReconcileFrames & 15) == 0 &&",
     f"if (!{SMP}.ENABLED && (++savesReconcileFrames & 15) == 0 &&"),
    # --- no debug/tuning globals (__minecraftTune, __minecraftFlags, ...)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tWebMemProbe.install();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tWebMemProbe.install();\n\t\t}}\n"),
    # --- profile/skin upload, relays (+ Open to LAN hook), LAN discovery: none
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebProfile.java",
     "\tpublic static void install() {\n\t\tTitleScreen.profileScreen = ProfileScreen::new;\n",
     f"\tpublic static void install() {{\n\t\tif ({SMP}.ENABLED) {{\n\t\t\treturn;\n\t\t}}\n"
     "\t\tTitleScreen.profileScreen = ProfileScreen::new;\n"),
    # --- packs: no file inputs/drop listener, no worlds import, no mods, no Mods button
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebPacks.java",
     "\tpublic static void install() {\n\t\tinstallFileInput(WebPacks::accept,",
     f"\tpublic static void install() {{\n\t\tif ({SMP}.ENABLED) {{\n\t\t\t{SMP}.installPacks();\n\t\t\treturn;\n\t\t}}\n"
     "\t\tinstallFileInput(WebPacks::accept,"),
    # --- mods: belt and braces, in case anything else ever calls WebMods.install()
    ("target_teavm_263/src/main/java/net/minecraft/client/web/mods/WebMods.java",
     "\t\tinstalled = true;\n\t\tbootedProfile = readBootedProfile();\n",
     f"\t\tinstalled = true;\n\t\tif ({SMP}.ENABLED) {{\n\t\t\treturn;\n\t\t}}\n\t\tbootedProfile = readBootedProfile();\n"),
]

# Mojang-class patch edits: (manifest family, [(anchor, replacement), ...]) applied to the generated source.
PATCH_EDITS = [
    ("net/minecraft/client/gui/Gui", [
        ("   public static java.util.function.@Nullable Consumer<Screen> webScreenChangeHook;\n",
         "   public static java.util.function.@Nullable Consumer<Screen> webScreenChangeHook;\n"
         "   public static java.util.function.@Nullable UnaryOperator<Screen> webScreenFilter; // SmpLock\n"),
        ("      this.screen = screen;\n      if (this.screen != null) {\n         this.screen.added();\n",
         "      if (webScreenFilter != null) { // SmpLock\n         screen = webScreenFilter.apply(screen);\n      }\n\n"
         "      this.screen = screen;\n      if (this.screen != null) {\n         this.screen.added();\n"),
    ]),
]


def fail(msg: str) -> None:
    sys.exit(f"apply_smp: {msg}\n(see client/UPSTREAM.md)")


def replace_once(text: str, anchor: str, new: str, where: str) -> str:
    n = text.count(anchor)
    if n != 1:
        fail(f"anchor found {n}x (need exactly 1) in {where}:\n---\n{anchor}---")
    return text.replace(anchor, new)


def copy_overlay(root: Path) -> None:
    src = HERE / "overlay"
    count = 0
    for f in src.rglob("*"):
        if f.is_file():
            dest = root / f.relative_to(src)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(f, dest)
            count += 1
    print(f"apply_smp: overlay copied ({count} files)")


def apply_text_edits(root: Path) -> None:
    for rel, anchor, new in EDITS:
        p = root / rel
        p.write_text(replace_once(p.read_text(encoding="utf-8"), anchor, new, rel), encoding="utf-8")
    print(f"apply_smp: {len(EDITS)} source edits applied")


def apply_patch_edits(root: Path) -> None:
    sys.path.insert(0, str(root / "scripts"))
    from source_edits import apply_edits, make_edits  # webcraft's own tooling

    def sha(text: str) -> str:
        return hashlib.sha256(text.encode("utf-8")).hexdigest()

    manifest_path = root / "patches" / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    for family, edits in PATCH_EDITS:
        entry = manifest["classes"][family]
        raw_path = root / "build" / "raw" / (family + ".java")
        if not raw_path.is_file():
            fail(f"{raw_path} missing; run 'python build.py sources' first")
        raw = raw_path.read_text(encoding="utf-8")
        if sha(raw) != entry["raw"]:
            fail(f"decompiled {family} doesn't match the manifest (stale build/raw?)")
        for output in entry["outputs"]:
            edits_path = root / "patches" / output["edits"]
            before = apply_edits(raw, json.loads(edits_path.read_text(encoding="utf-8")))
            if sha(before) != output["sha256"]:
                fail(f"upstream patch for {output['path']} doesn't produce its manifest sha (unexpected)")
            after = before
            for anchor, new in edits:
                after = replace_once(after, anchor, new, output["path"])
            new_edits = make_edits(raw, after)
            if apply_edits(raw, new_edits) != after:
                fail(f"regenerated edits for {output['path']} don't reproduce the edited source")
            edits_path.write_text(json.dumps(new_edits, separators=(",", ":"), ensure_ascii=False), encoding="utf-8")
            output["sha256"] = sha(after)
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"apply_smp: {len(PATCH_EDITS)} Mojang-class patch(es) regenerated")


def main() -> None:
    root = Path(sys.argv[1]).resolve()
    if "SmpLock" in (root / EDITS[0][0]).read_text(encoding="utf-8"):
        fail("tree already has SMP edits; client/build.sh resets to clean upstream first")
    copy_overlay(root)
    apply_text_edits(root)
    apply_patch_edits(root)


if __name__ == "__main__":
    main()
