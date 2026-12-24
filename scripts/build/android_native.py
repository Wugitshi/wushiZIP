"""Build the pinned HatchZip Android ARM64 JNI library."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
TARGET = "aarch64-linux-android"
TOOLCHAIN = "1.98.1"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    cache = ROOT / "artifacts/dependencies/hatchzip-android"
    subprocess.run([sys.executable, ROOT / "android/android/hatchzip/prepare_source.py", "--cache", cache],
                   check=True)
    tools = args.ndk.resolve() / "toolchains/llvm/prebuilt/windows-x86_64/bin"
    cc = tools / f"{TARGET}26-clang.cmd"
    cxx = tools / f"{TARGET}26-clang++.cmd"
    ar = tools / "llvm-ar.exe"
    for tool in (cc, cxx, ar):
        if not tool.is_file():
            raise FileNotFoundError(tool)
    target_dir = cache / "target"
    env = dict(os.environ, CC_aarch64_linux_android=str(cc), CXX_aarch64_linux_android=str(cxx),
               AR_aarch64_linux_android=str(ar), CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=str(cc),
               CARGO_TARGET_DIR=str(target_dir))
    subprocess.run(["rustup", "run", TOOLCHAIN, "cargo", "build", "--offline", "--release",
                    "-p", "hatchzip-android", "--target", TARGET, "--features", "rar"],
                   cwd=cache / "source", env=env, check=True)
    output = args.output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(target_dir / TARGET / "release/libhatchzip_android.so", output)


if __name__ == "__main__":
    main()
