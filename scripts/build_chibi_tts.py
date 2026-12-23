#!/usr/bin/env python3
"""Build libchibi_tts.so (chibi-yomi and chibi-tts, Japanese text to speech, with a JNI bridge) for Android armeabi-v7a.

    python scripts/build_chibi_tts.py          build, strip and verify the library
    python scripts/build_chibi_tts.py --test   run the crate's tests on this machine instead

The steps, and chibi-runtime's pinned commit, are those of build_chibi_wakeword.py. The runtime is checked out apart from
that one's, with another patch on top of the same NEON kernels: native/chibi_tts/chibi-runtime-tts-neon.patch.
"""

from __future__ import annotations

import argparse
import hashlib
import shutil
import subprocess

from build_chibi_wakeword import BENCH, CRATE as WAKEWORD_CRATE, EXE, ROOT, build, prepare_runtime, run, rust_env, verify
from ndk import find_ndk_bin

CRATE = ROOT / "native" / "chibi_tts"
WORK = ROOT / "downloads" / "chibi-tts"
MODELS = WORK / "models"
OUT = ROOT / "app" / "src" / "main" / "jniLibs" / "armeabi-v7a" / "libchibi_tts.so"
PATCHES = [WAKEWORD_CRATE / "chibi-runtime-neon.patch", CRATE / "chibi-runtime-tts-neon.patch"]

JNI_PREFIX = "Java_jp_nuits_echomuse_tts_ChibiTtsNative_"
JNI_METHODS = {"nativeCreate", "nativeDestroy", "nativeListVoices", "nativeSynthesize", "nativeIsNeonEnabled"}


def test(env: dict[str, str]) -> None:
    cmd = ["cargo", "test", "--release", "--locked"]
    if (MODELS / "chibi-tts-int4.gguf").is_file():
        env = {**env, "CHIBI_TTS_MODELS": str(MODELS)}
        cmd += ["--", "--include-ignored", "--nocapture"]
    else:
        print(f"No models in {MODELS}: the tests on them are left out", flush=True)
    subprocess.run(cmd, cwd=CRATE, env=env, check=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--test", action="store_true", help="run the crate's tests on this machine instead of building")
    args = parser.parse_args()

    env = rust_env(WORK / "target")
    prepare_runtime(WORK, PATCHES)
    if args.test:
        test(env)
        return

    ndk_bin = find_ndk_bin(BENCH / "ndk")
    print(f"Using NDK toolchain: {ndk_bin}", flush=True)
    # The crate's own library has another name, since chibi_tts is the runtime's.
    built = build(env, ndk_bin, CRATE, "libchibi_tts_jni.so", (f"-Clink-arg=-Wl,-soname,{OUT.name}",))
    stripped = WORK / OUT.name
    run([ndk_bin / f"llvm-strip{EXE}", "--strip-unneeded", "-o", stripped, built])
    verify(stripped, ndk_bin, JNI_PREFIX, JNI_METHODS)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(stripped, OUT)
    print(f"SUCCESS: {OUT} ({OUT.stat().st_size:,} bytes, sha256 {hashlib.sha256(OUT.read_bytes()).hexdigest()})")


if __name__ == "__main__":
    main()
