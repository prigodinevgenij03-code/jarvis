#!/usr/bin/env python3
"""Verify the self-contained Qwen APK is complete, intact and below the size budget."""
import hashlib
import sys
from pathlib import Path
from zipfile import ZIP_STORED, BadZipFile, ZipFile

MODEL = "assets/models/qwen2.5-1.5b-instruct-q4_k_m.gguf"
LICENSE = "assets/licenses/QWEN-APACHE-2.0.txt"
MODEL_SIZE = 1_117_320_736
MODEL_SHA256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"
MAX_APK_BYTES = 2 * 1024 * 1024 * 1024
ABI = "arm64-v8a"
REQUIRED_LIBRARIES = (
    "libllama_server.so",
    "libsherpa-onnx-jni.so",
    "libsherpa-onnx-c-api.so",
    "libsherpa-onnx-cxx-api.so",
    "libonnxruntime.so",
)


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)


def main() -> None:
    if len(sys.argv) != 2:
        fail("usage: check-preloaded-apk.py path/to/app-arm64-v8a-preloaded.apk")

    apk = Path(sys.argv[1])
    if not apk.is_file():
        fail(f"APK not found: {apk}")
    if apk.stat().st_size > MAX_APK_BYTES:
        fail(f"APK exceeds 2 GiB: {apk.stat().st_size:,} bytes")

    try:
        with ZipFile(apk) as package:
            infos = {item.filename: item for item in package.infolist()}
            model = infos.get(MODEL)
            if model is None:
                fail(f"embedded model asset is missing: {MODEL}")
            if model.file_size != MODEL_SIZE:
                fail(f"embedded model size mismatch: {model.file_size:,} != {MODEL_SIZE:,}")
            if model.compress_type != ZIP_STORED:
                fail("GGUF must be stored uncompressed in the APK")

            sha = hashlib.sha256()
            with package.open(MODEL) as stream:
                while True:
                    block = stream.read(1024 * 1024)
                    if not block:
                        break
                    sha.update(block)
            actual_sha = sha.hexdigest()
            if actual_sha != MODEL_SHA256:
                fail(f"embedded model SHA-256 mismatch: {actual_sha}")

            ggufs = [name for name in infos if name.startswith("assets/models/") and name.endswith(".gguf")]
            if ggufs != [MODEL]:
                fail(f"expected exactly one bundled GGUF model, found: {ggufs}")

            license_info = infos.get(LICENSE)
            if license_info is None:
                fail("Qwen Apache 2.0 license is missing from the APK")
            license_text = package.read(LICENSE).decode("utf-8", errors="replace")
            if "Apache License" not in license_text or "Version 2.0" not in license_text:
                fail("bundled license does not identify Apache License 2.0")

            lib_prefix = f"lib/{ABI}/"
            libraries = {name[len(lib_prefix):] for name in infos if name.startswith(lib_prefix) and name.endswith(".so")}
            missing = sorted(set(REQUIRED_LIBRARIES) - libraries)
            if missing:
                fail(f"required native libraries are missing for {ABI}: {missing}")
    except BadZipFile as error:
        fail(f"invalid APK ZIP archive: {error}")

    print(f"{apk.name}: {apk.stat().st_size:,} bytes (under 2 GiB)")
    print(f"Qwen GGUF: {MODEL_SIZE:,} bytes, SHA-256 verified")
    print(f"License: Apache 2.0")
    print(f"Native runtime: {ABI} verified")


if __name__ == "__main__":
    main()
