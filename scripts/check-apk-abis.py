"""Check that each generated APK contains all required native engines for its advertised ABI."""
import sys
from pathlib import Path
from zipfile import ZipFile

# ELF class (32/64 bit) and e_machine for each supported Android ABI.
ARCH = {"arm64-v8a": (2, 183)}
variant = sys.argv[1]
directory = Path("app/build/outputs/apk") / variant
expected_apks = {f"app-{abi}-{variant}.apk" for abi in ARCH}
actual_apks = {p.name for p in directory.glob(f"app*-{variant}.apk")}
if actual_apks != expected_apks:
    sys.exit(f"{directory}: expected APKs {sorted(expected_apks)}, found {sorted(actual_apks)}")

for abi in ARCH:
    apk = directory / f"app-{abi}-{variant}.apk"
    expected = {abi}
    with ZipFile(apk) as package:
        libraries = [p for p in package.namelist() if p.startswith("lib/") and p.endswith(".so")]
        packaged = {p.split("/")[1] for p in libraries}
        if packaged != expected:
            sys.exit(f"{apk}: expected {expected}, found {packaged}")
        required = [
            "libllama_server.so",
            "libsherpa-onnx-jni.so",
            "libsherpa-onnx-c-api.so",
            "libsherpa-onnx-cxx-api.so",
            "libonnxruntime.so",
        ]
        for library in required:
            with package.open(f"lib/{abi}/{library}") as binary:
                header = binary.read(20)
            elf_class = header[4] if len(header) >= 20 else None
            machine = int.from_bytes(header[18:20], "little") if len(header) >= 20 else None
            if header[:4] != b"\\x7fELF" or (elf_class, machine) != ARCH[abi]:
                sys.exit(f"{apk}: incorrect binary for {abi}/{library}")
    print(f"{apk.name}: {', '.join(sorted(packaged))}")
