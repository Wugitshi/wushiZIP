"""Smoke-test a Windows build using its self-contained installer."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def verify(build, output):
    output.mkdir(parents=True)
    standalone = output / "standalone"
    standalone.mkdir()
    setup = standalone / "wushiZIP-Setup.exe"
    shutil.copy2(build / "installer" / setup.name, setup)

    target = output / "installed"
    report = output / "install.json"
    command = [setup, "--install-to", target, "--no-shell", "--no-start-menu", "--no-desktop",
               "--no-uninstall-entry", "--report", report]
    env = dict(os.environ, DOTNET_ROOT=str(output / "no-dotnet"),
               DOTNET_ROOT_X64=str(output / "no-dotnet"), DOTNET_MULTILEVEL_LOOKUP="0")

    subprocess.run(command, cwd=standalone, env=env, timeout=90, check=True)
    if not json.loads(report.read_text(encoding="utf-8-sig"))["Success"]:
        raise RuntimeError("Install report indicates failure.")
    files = [p.relative_to(build / "app") for p in (build / "app").rglob("*") if p.is_file()]
    if not files or any(digest(build / "app" / p) != digest(target / p) for p in files):
        raise RuntimeError("Installed files differ from the application artifact.")
    if (target / "data").exists() or list(standalone.iterdir()) != [setup]:
        raise RuntimeError("Installer created unexpected data or companion files.")

    data = target / "data"
    data.mkdir()
    marker = data / "preserve.txt"
    marker.write_text("preserve", encoding="utf-8")
    unknown = target / "preserve-user.txt"
    unknown.write_text("preserve", encoding="utf-8")
    stale = target / "obsolete-managed.txt"
    stale.write_text("obsolete", encoding="utf-8")
    manifest = target / "wushiZIP-install-manifest.txt"
    with manifest.open("a", encoding="utf-8") as file:
        file.write("\nobsolete-managed.txt\n")
    subprocess.run(command, cwd=standalone, env=env, timeout=90, check=True)
    if stale.exists() or any(p.read_text(encoding="utf-8") != "preserve" for p in (marker, unknown)):
        raise RuntimeError("Upgrade did not preserve user data and remove the obsolete managed file.")
    print(f"Verified standalone installation, {len(files)} payload files, and upgrade behavior.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="Path to a new test directory")
    args = parser.parse_args()
    verify(args.build.resolve(), args.output.resolve())


if __name__ == "__main__":
    main()
