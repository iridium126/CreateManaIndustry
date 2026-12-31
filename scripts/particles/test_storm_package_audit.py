"""Synthetic nested distribution tests; these do not build or load native DLLs."""
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from audit_storm_package import MOD_PACKAGE, MOD_SOURCE, PARTICLE_SHADERS, ROOT, audit, digest, protocol_versions


class StormPackageAuditTests(unittest.TestCase):
    def write(self, relative_path, content):
        path = self.root / relative_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.jar = self.root / "distribution.jar"
        self.shader = (PARTICLE_SHADERS / "probe.comp").as_posix()
        mod_class = (MOD_PACKAGE / "CreateManaIndustry.class").as_posix()
        module = "native/particles/windows-x86_64"
        self.entries = {
            self.shader: b"shader source",
            mod_class: b"compiled result",
            module + "/release.properties": b"optixVersion=1\ndxrVersion=1\n",
        }
        self.write(Path("src/main/resources") / self.shader, self.entries[self.shader])
        self.write(Path("build/classes/java/main") / mod_class, self.entries[mod_class])
        self.write(MOD_SOURCE, (ROOT / MOD_SOURCE).read_bytes())
        self.write("src/main/gpu/particle-resources.json", b'{"constants":{"ABI":13}}')
        for backend, dll in (("optix", "CmiParticleOptix.dll"), ("dxr", "CmiParticleDxr.dll")):
            binary = backend.encode()
            self.entries[f"{module}/{dll}"] = binary
            metadata = dict(dll=dll, platform="windows-x86_64", abi=13,
                            embedded_device_programs=True, dll_sha256=digest(binary), version="1")
            self.write(f"src/main/native/prebuilt/windows-x86_64/particle-{backend}.json",
                       json.dumps(metadata).encode())
        for item in ("dome-template-v4.bin", "helix-template-v1.bin", "helix-template-v2.bin", "quadratic-c050.bin", "quadratic-c050-fit.json"):
            self.entries[f"data/createmanaindustry/{item}"] = b"fixture"

    def snapshot(self):
        nested = io.BytesIO()
        with zipfile.ZipFile(nested, "w") as jar:
            for name, value in self.entries.items():
                jar.writestr(name, value)
        with zipfile.ZipFile(self.jar, "w") as jar:
            jar.writestr("META-INF/jars/createmanaindustry.jar", nested.getvalue())
        return audit(self.root, self.jar)

    def test_production_source_accepts_default_and_packet_specific_protocols(self):
        report = self.snapshot()
        self.assertEqual(report["mismatches"], [])
        self.assertEqual(report["bundled_validation_fixtures"], [])
        self.assertEqual(report["protocol"], "43")
        self.assertEqual(report["packet_protocol_overrides"], ["34", "35", "36"])
        self.assertEqual(protocol_versions('event.registrar(MODID).versioned("42")'), ("42", []))

    def test_modified_source_bytes_and_leaked_fixture_are_reported(self):
        spear = "data/createmanaindustry/helix-template-v2.bin"
        del self.entries[spear]
        self.entries[self.shader] = b"stale"
        self.entries["some/ModelGpuValidation.class"] = b"should not ship"
        report = self.snapshot()
        self.assertIn(self.shader + " bytes", report["mismatches"])
        self.assertIn(spear, report["mismatches"])
        self.assertEqual(report["bundled_validation_fixtures"], ["some/ModelGpuValidation.class"])
