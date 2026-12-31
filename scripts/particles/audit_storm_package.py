"""Check nested distribution contents and report protocol versions from its production source."""
import hashlib
import io
import json
from pathlib import Path
import re
import sys
import zipfile


def digest(data):
    return hashlib.sha256(data).hexdigest()


ROOT = Path(__file__).resolve().parents[2]
MOD_SOURCE = Path("src/main/java/com/iridium126/createmanaindustry/CreateManaIndustry.java")
MOD_PACKAGE = Path("com/iridium126/createmanaindustry")
PARTICLE_SHADERS = Path("assets/createmanaindustry/shaders/particles")


def protocol_versions(source):
    defaults = re.findall(r'registrar\(MODID\)\.versioned\("([^"]+)"\)', source)
    overrides = sorted(set(re.findall(r'\bregistrar\.versioned\("([^"]+)"\)\.play', source)))
    return defaults[0] if len(defaults) == 1 else None, overrides


def audit(root, jar):
    mismatches = []
    native = {}
    with zipfile.ZipFile(jar) as outer:
        with zipfile.ZipFile(io.BytesIO(outer.read("META-INF/jars/createmanaindustry.jar"))) as mod:
            names = set(mod.namelist())
            def require(name):
                if name not in names:
                    mismatches.append(name)
            resources = root / "src/main/resources"
            shaders = sorted(path for path in (resources / PARTICLE_SHADERS).rglob("*") if path.is_file())
            for path in shaders:
                name = path.relative_to(resources).as_posix()
                require(name)
                if name in names and mod.read(name) != path.read_bytes():
                    mismatches.append(name + " bytes")
            classes = []
            base = root / "build/classes/java/main"
            for package in ("client/allaystorm", "content/allaystorm", "client/gpu", "client/particles/engine", "client/particles/shaderpack", "mixin/allaystorm"):
                classes += sorted((base / MOD_PACKAGE / package).rglob("*.class"))
            classes.append(base / MOD_PACKAGE / "CreateManaIndustry.class")
            for path in classes:
                name = path.relative_to(base).as_posix()
                require(name)
                if not path.is_file() or (name in names and mod.read(name) != path.read_bytes()):
                    mismatches.append(name + " build output")
            release = root / "src/main/native/prebuilt/windows-x86_64"
            module = "native/particles/windows-x86_64/"
            properties_path = module + "release.properties"
            require(properties_path)
            properties = dict(line.split("=", 1) for line in mod.read(properties_path).decode("utf-8").splitlines()
                              if "=" in line) if properties_path in names else {}
            abi = json.loads((root / "src/main/gpu/particle-resources.json").read_text(encoding="utf-8"))["constants"]["ABI"]
            for backend, dll in (("optix", "CmiParticleOptix.dll"), ("dxr", "CmiParticleDxr.dll")):
                manifest = release / f"particle-{backend}.json"
                metadata = json.loads(manifest.read_text(encoding="utf-8"))
                path = module + dll
                bundled = mod.read(path) if path in names else b""
                require(path)
                if (metadata["dll"] != dll or metadata["platform"] != "windows-x86_64" or metadata["abi"] != abi
                        or not metadata["embedded_device_programs"] or digest(bundled) != metadata["dll_sha256"]):
                    mismatches.append(path)
                if properties.get(backend + "Version") != metadata["version"]:
                    mismatches.append(properties_path + " " + backend)
                native[backend] = dict(version=metadata["version"], abi=abi, sha256=digest(bundled), bytes=len(bundled))
            mismatches.extend(sorted(name for name in names if name.startswith("native/particle-rt/")))
            for template in ("dome-template-v4.bin", "helix-template-v1.bin", "helix-template-v2.bin", "quadratic-c050.bin", "quadratic-c050-fit.json"):
                require("data/createmanaindustry/" + template)
            fixtures = [name for name in names if re.search(r"GameTests|GpuValidation|/gametest/|\.validation\.json$|dome-v4-source|allaystorm/.*certificate", name)]
    protocol, overrides = protocol_versions((root / MOD_SOURCE).read_text(encoding="utf-8"))
    return dict(jar=str(jar.resolve()), bytes=jar.stat().st_size,
                shaders_verified=len(shaders), classes_verified=len(classes),
                protocol=protocol, packet_protocol_overrides=overrides, native=native,
                mismatches=sorted(set(mismatches)), bundled_validation_fixtures=sorted(fixtures))


def main():
    version = re.search(r"^mod_version=(.+)$", (ROOT / "gradle.properties").read_text(encoding="utf-8"), re.M)[1].strip()
    jar = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / f"build/libs/createmanaindustry-{version}.jar"
    result = audit(ROOT, jar)
    output = ROOT / "build/benchmarks/current/storm-package-audit.json"
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))
    if result["mismatches"] or result["bundled_validation_fixtures"] or not result["protocol"]:
        raise SystemExit("Distribution audit failed")


if __name__ == "__main__":
    main()
