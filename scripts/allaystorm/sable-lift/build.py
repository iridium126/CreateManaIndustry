"""Build the Windows x64 CMI companion against the pinned Sable workspace."""

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import tempfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
WORK = ROOT / "build/sable-lift"
PREBUILT = ROOT / "src/main/native/prebuilt/windows-x86_64/sable_lift"
SOURCE = ROOT / "src/main/native/sable_lift"
MANIFEST = (SOURCE / "abi.properties").read_text(encoding="utf-8")
ABI = dict(line.split("=", 1) for line in MANIFEST.splitlines())
TAG = f"mc1.21.1-{ABI['sable.version']}-neoforge"
COMMIT = ABI["sable.commit"]
RAPIER = ABI["rapier.commit"]
TOOLCHAIN = "+nightly-2026-01-29"
TARGET = "x86_64-pc-windows-msvc"


def git(*args):
    return subprocess.check_output(["git", *map(str, args)])


def checkout():
    upstream = ROOT / ".gradle/sable-lift/upstream"
    if not upstream.exists():
        subprocess.run(["git", "-c", "core.autocrlf=false", "clone", "--depth", "1",
                        "--branch", TAG, "https://github.com/ryanhcode/sable.git", upstream], check=True)
    if git("-C", upstream, "rev-parse", "HEAD").decode().strip() != COMMIT:
        raise SystemExit(f"Expected Sable {COMMIT} in {upstream}")
    return upstream


def prepare_workspace(upstream, destination):
    # Materialize only the pinned files. Local edits in the upstream checkout cannot affect layout.
    prefix = "sable_rapier/src/main/rust/"
    paths = git("-C", upstream, "ls-tree", "-r", "--name-only", COMMIT, prefix).decode().splitlines()
    for path in paths:
        relative = path.removeprefix(prefix)
        output = destination / relative
        output.parent.mkdir(parents=True, exist_ok=True)
        data = git("-C", upstream, "show", f"{COMMIT}:{path}")
        if relative.startswith("rapier/src/") and relative.endswith(".rs"):
            # Keep the original types and compiler settings, but export only CMI JNI methods.
            data = re.sub(rb"^#\[unsafe\(no_mangle\)\]\r?\n", b"", data, flags=re.MULTILINE)
            if relative == "rapier/src/lib.rs":
                data += b"\nmod cmi_lift;\n"
        output.write_bytes(data)
    shutil.copyfile(SOURCE / "cmi_lift.rs", destination / "rapier/src/cmi_lift.rs")
    if f"#{RAPIER}" not in (destination / "Cargo.lock").read_text(encoding="utf-8"):
        raise SystemExit("Sable does not use the expected Rapier revision")
    if f'channel = "{TOOLCHAIN[1:]}"' not in (destination / "rust-toolchain.toml").read_text(encoding="utf-8"):
        raise SystemExit("Sable does not use the expected Rust toolchain")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test", action="store_true", help="Run the native collision group tests")
    parser.add_argument("--install", action="store_true", help="Update CMI's checked-in prebuilt resources")
    args = parser.parse_args()
    WORK.mkdir(parents=True, exist_ok=True)
    upstream = checkout()
    target_dir = WORK / "companion-target"
    cargo = ["cargo", TOOLCHAIN]
    common = ["--locked", "--release", "-p", "sable_rapier", "--target", TARGET,
              "--target-dir", target_dir]
    with tempfile.TemporaryDirectory(prefix="companion-source-", dir=WORK) as scratch:
        source = Path(scratch)
        prepare_workspace(upstream, source)
        if args.test:
            subprocess.run(cargo + ["test", *common, "--lib", "cmi_lift::tests"], cwd=source, check=True)
        subprocess.run(cargo + ["build", *common, "--lib"], cwd=source, check=True)
        # Resolve the license from the same locked workspace that produced the companion.
        repository = subprocess.check_output(
            cargo + ["metadata", "--offline", "--locked", "--format-version=1", "--filter-platform", TARGET],
            cwd=source)
        rapier = next(package for package in json.loads(repository)["packages"]
                      if package["name"] == "rapier3d" and package["source"].endswith(f"#{RAPIER}"))

    dll = target_dir / TARGET / "release/sable_rapier.dll"
    out = PREBUILT if args.install else WORK / "companion/windows-x86_64"
    out.mkdir(parents=True, exist_ok=True)
    content = dll.read_bytes()
    (out / "cmi_sable_lift.dll").write_bytes(content)
    (out / "LICENSE-Sable.md").write_bytes(git("-C", upstream, "show", f"{COMMIT}:LICENSE.md"))
    shutil.copyfile(Path(rapier["manifest_path"]).parents[2] / "LICENSE", out / "LICENSE-Rapier.txt")
    source_hash = hashlib.sha256((SOURCE / "cmi_lift.rs").read_bytes().replace(b"\r\n", b"\n")).hexdigest()
    (out / "release.properties").write_text(
        MANIFEST.rstrip() + "\n" + f"companion.source.sha256={source_hash}\n"
        + f"companion.dll.sha256={hashlib.sha256(content).hexdigest()}\n",
        encoding="utf-8", newline="\n")
    print(out)


if __name__ == "__main__":
    main()
