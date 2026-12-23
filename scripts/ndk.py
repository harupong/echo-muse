"""Where the Android NDK's command-line tools are."""

from __future__ import annotations

import os
import platform
from pathlib import Path


def find_ndk_bin(local: Path | None = None) -> Path:
    """The folder of the NDK's clang and llvm tools: of the NDK that ANDROID_NDK_HOME, ANDROID_NDK_ROOT or NDK_HOME names,
    else of the newest under `local`, else of the newest in the Android SDK."""
    roots = [Path(os.environ[key]) for key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "NDK_HOME") if os.environ.get(key)]
    folders = [local] if local else []
    folders += [Path(os.environ[key]) / "ndk" for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT") if os.environ.get(key)]
    if os.environ.get("LOCALAPPDATA"):
        folders.append(Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "ndk")
    folders += [Path.home() / "Android" / "Sdk" / "ndk", Path.home() / "Library" / "Android" / "sdk" / "ndk"]
    for folder in folders:
        if folder.is_dir():
            roots += sorted((p for p in folder.iterdir() if p.is_dir()), reverse=True)

    hosts = {"Windows": ["windows-x86_64"], "Darwin": ["darwin-x86_64", "darwin-aarch64"]}.get(platform.system(), ["linux-x86_64"])
    exe = ".exe" if os.name == "nt" else ""
    for root in roots:
        for host in hosts:
            tools = root / "toolchains" / "llvm" / "prebuilt" / host / "bin"
            if (tools / f"clang{exe}").is_file():
                return tools
    raise RuntimeError("Android NDK not found. Set ANDROID_NDK_HOME, or install the NDK in the Android SDK.")
