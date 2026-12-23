#!/usr/bin/env python3
"""Build libchibi_wakeword.so (chibi-asr's streaming kana CTC head with a JNI bridge) for Android armeabi-v7a.

    python scripts/build_chibi_wakeword.py          build, strip and verify the library
    python scripts/build_chibi_wakeword.py --test   run the crate's tests on this machine instead

chibi-runtime is checked out at a pinned commit under downloads/ and patched with native/chibi_wakeword/*.patch.
Building again in the same directory gives the same bytes; in another one, the same code in another order, since cargo
hashes the paths of the crates.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import subprocess
from pathlib import Path

from ndk import find_ndk_bin

ROOT = Path(__file__).resolve().parents[1]
CRATE = ROOT / "native" / "chibi_wakeword"
BENCH = ROOT / "downloads" / "chibi-bench"
WORK = ROOT / "downloads" / "chibi-wakeword"
TARGET_DIR = WORK / "target"
OUT = ROOT / "app" / "src" / "main" / "jniLibs" / "armeabi-v7a" / "libchibi_wakeword.so"

RUNTIME_URL = "https://github.com/simulacra-inc/chibi-runtime.git"
RUNTIME_COMMIT = "bb96ae281328cd475a12f19dbeff5b04fd86e46e"
PATCHES = [CRATE / "chibi-runtime-neon.patch", CRATE / "chibi-runtime-live.patch"]

RUST_VERSION = "1.95.0"
TARGET = "armv7-linux-androideabi"
CLANG_TARGET = "armv7a-linux-androideabi28"
EXE = ".exe" if os.name == "nt" else ""

JNI_PREFIX = "Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_"
JNI_METHODS = {"nativeCreate", "nativeDestroy", "nativeReset", "nativeFeed24k", "nativeIsNeonEnabled"}
SYSTEM_LIBS = {"libc.so", "libdl.so", "liblog.so", "libm.so"}


def run(cmd: list[str | Path], **kwargs) -> str:
    res = subprocess.run([str(c) for c in cmd], stdout=subprocess.PIPE, text=True, encoding="utf-8", **kwargs)
    if res.returncode != 0:
        raise RuntimeError(f"Failed ({res.returncode}): {' '.join(str(c) for c in cmd)}")
    return res.stdout


def rust_env(target_dir: Path = TARGET_DIR) -> dict[str, str]:
    """The environment with the pinned Rust: the one under downloads/chibi-bench if it is there, else the one on PATH."""
    env = dict(os.environ)
    local = BENCH / "rust"
    if (local / "cargo" / "bin" / f"cargo{EXE}").exists():
        env["RUSTUP_HOME"] = str(local / "rustup")
        env["CARGO_HOME"] = str(local / "cargo")
        env["PATH"] = f"{local / 'cargo' / 'bin'}{os.pathsep}{env['PATH']}"
    if not shutil.which("cargo", path=env["PATH"]):
        raise RuntimeError(f"Rust not found. Install rustup (https://rustup.rs); it fetches Rust {RUST_VERSION} by itself.")
    version = run(["rustc", "--version"], cwd=CRATE, env=env).split()[1]
    if version != RUST_VERSION:
        raise RuntimeError(f"rustc is {version}; the NEON kernels need exactly {RUST_VERSION}")
    # Flags from outside would add to or replace the ones below.
    for key in ("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS", "CARGO_BUILD_TARGET"):
        env.pop(key, None)
    env["CARGO_TARGET_DIR"] = str(target_dir)
    return env


def prepare_runtime(work: Path = WORK, patches: list[Path] = PATCHES) -> None:
    """The pinned commit with the patches applied, in work/chibi-runtime, made anew when either has changed."""
    runtime = work / "chibi-runtime"
    digest = hashlib.sha256(RUNTIME_COMMIT.encode())
    for patch in patches:
        digest.update(patch.read_bytes())
    stamp = work / "chibi-runtime.stamp"
    if runtime.is_dir() and stamp.is_file() and stamp.read_text() == digest.hexdigest():
        return
    stamp.unlink(missing_ok=True)
    if runtime.exists():
        shutil.rmtree(runtime)
    work.mkdir(parents=True, exist_ok=True)
    local = BENCH / "chibi-runtime"
    source = str(local) if (local / ".git").exists() else RUNTIME_URL
    print(f"Checking out chibi-runtime {RUNTIME_COMMIT[:12]} from {source} ...", flush=True)
    run(["git", "clone", "--quiet", "--no-checkout", "-c", "core.autocrlf=false", source, runtime])
    run(["git", "-C", runtime, "checkout", "--quiet", "--detach", RUNTIME_COMMIT])
    for patch in patches:
        run(["git", "-C", runtime, "apply", "--whitespace=nowarn", patch])
    stamp.write_text(digest.hexdigest())


def test(env: dict[str, str]) -> None:
    cmd = ["cargo", "test", "--release", "--locked"]
    model, audio = BENCH / "models" / "chibi-asr-int4.gguf", BENCH / "audio"
    if model.is_file() and audio.is_dir():
        env = {**env, "CHIBI_ASR_MODEL": str(model), "CHIBI_ASR_AUDIO": str(audio)}
        cmd += ["--", "--include-ignored", "--nocapture"]
    else:
        print(f"No {model} and {audio}: the tests on the real model are left out", flush=True)
    subprocess.run(cmd, cwd=CRATE, env=env, check=True)


def build(env: dict[str, str], ndk_bin: Path, crate: Path = CRATE, lib: str = "libchibi_wakeword.so", extra: tuple[str, ...] = ()) -> Path:
    cargo_home = Path(env.get("CARGO_HOME", Path.home() / ".cargo"))
    flags = [
        # chibi-core's NEON code asks for neon and vfp4; +neon alone, without this CPU, builds the scalar code.
        "-Ctarget-cpu=cortex-a53",
        "-Ctarget-feature=+neon",
        f"-Clinker={ndk_bin / f'clang{EXE}'}",
        f"-Clink-arg=--target={CLANG_TARGET}",
        "-Clink-arg=-Wl,-z,defs",
        # The last prefix that matches is used.
        f"--remap-path-prefix={ROOT}=.",
        f"--remap-path-prefix={cargo_home}=cargo",
        *extra,
    ]
    env = {**env, "RUSTC_BOOTSTRAP": "1", "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(flags)}
    subprocess.run(["cargo", "build", "--release", "--locked", "--lib", "--target", TARGET], cwd=crate, env=env, check=True)
    return Path(env["CARGO_TARGET_DIR"]) / TARGET / "release" / lib


def verify(so: Path, ndk_bin: Path, prefix: str = JNI_PREFIX, methods: set[str] = JNI_METHODS) -> None:
    """Raises unless `so` exports exactly the JNI methods, needs only system libraries and has the NEON kernels."""
    symbols = run([ndk_bin / f"llvm-nm{EXE}", "-D", "--defined-only", so])
    exported = {line.split()[-1].split("@")[0] for line in symbols.splitlines() if line.strip()}
    want = {prefix + name for name in methods}
    if exported != want:
        raise RuntimeError(f"Exports differ: missing {sorted(want - exported)}, unexpected {sorted(exported - want)}")

    readelf = run([ndk_bin / f"llvm-readelf{EXE}", "--file-header", "--dynamic-table", so])
    if not re.search(r"Class:\s+ELF32", readelf) or not re.search(r"Machine:\s+ARM\b", readelf):
        raise RuntimeError("Not a 32-bit ARM library")
    needed = set(re.findall(r"\(NEEDED\).*\[(.+?)\]", readelf))
    if not needed <= SYSTEM_LIBS:
        raise RuntimeError(f"Needs libraries that are not the system's: {sorted(needed - SYSTEM_LIBS)}")

    # Rust's code for this target is Thumb. A stripped library no longer says so, and is read as ARM, that is as nonsense,
    # unless told.
    code = run([ndk_bin / f"llvm-objdump{EXE}", "-d", "--no-show-raw-insn", "--triple=thumbv7-linux-androideabi", "--mattr=+neon", so])
    print(f"Exports: {', '.join(sorted(name.removeprefix(prefix) for name in exported))}")
    print(f"Needs: {', '.join(sorted(needed))}")
    # The first are the rounded kernels' products, the second the exact ones'.
    for name, pattern in [("vmla.i16", r"\bvmla\.i16\s+q"), ("vmla.f32", r"\bvmla\.f32\s+q")]:
        count = len(re.findall(pattern, code))
        if not count:
            raise RuntimeError(f"No NEON {name} in the library")
        print(f"NEON {name}: {count}")
    if str(Path.home()).encode() in so.read_bytes():
        raise RuntimeError("The library holds paths of this machine")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--test", action="store_true", help="run the crate's tests on this machine instead of building")
    args = parser.parse_args()

    env = rust_env()
    prepare_runtime()
    if args.test:
        test(env)
        return

    ndk_bin = find_ndk_bin(BENCH / "ndk")
    print(f"Using NDK toolchain: {ndk_bin}", flush=True)

    built = build(env, ndk_bin)
    stripped = WORK / "libchibi_wakeword.so"
    run([ndk_bin / f"llvm-strip{EXE}", "--strip-unneeded", "-o", stripped, built])
    verify(stripped, ndk_bin)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(stripped, OUT)
    print(f"SUCCESS: {OUT} ({OUT.stat().st_size:,} bytes, sha256 {hashlib.sha256(OUT.read_bytes()).hexdigest()})")


if __name__ == "__main__":
    main()
