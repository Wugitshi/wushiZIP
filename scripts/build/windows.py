"""Build the Windows x64 application and single-file installer."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[2]
ARTIFACTS = ROOT / "artifacts"
ZS_TAG = "v26.05-v1.5.7-R1"
ZS_ASSET = "7z26.05-zstd-x64.exe"
ZS_SHA256 = "430e398037520a52a35dedf45472eb3ea62073b7bf53bfdd37d2b663f50f5530"


def run(*args, env=None, cwd=ROOT):
    subprocess.run([os.fspath(arg) for arg in args], cwd=cwd, env=env, check=True)


def required_file(path):
    if not path.is_file():
        raise FileNotFoundError(path)
    return path


def installed_7zip():
    for candidate in (
        shutil.which("7z.exe"),
        Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "7-Zip/7z.exe",
    ):
        if candidate and Path(candidate).is_file():
            return Path(candidate)
    raise FileNotFoundError("Install 7-Zip or specify --extractor.")


def java_tool(name):
    if java_home := os.environ.get("JAVA_HOME"):
        return required_file(Path(java_home) / "bin" / name)
    if executable := shutil.which(name):
        return Path(executable)
    raise FileNotFoundError("Set JAVA_HOME or add the JDK bin directory to PATH.")


def fetch_verified(cache, url, sha256):
    package = cache / url.rsplit("/", 1)[1]
    if package.is_file() and hashlib.sha256(package.read_bytes()).hexdigest() == sha256:
        return package
    with tempfile.TemporaryDirectory(dir=cache) as temp:
        downloaded = Path(temp) / package.name
        run("curl.exe", "--fail", "--silent", "--show-error", "--location", "--http1.1",
            "--retry", "3", "--connect-timeout", "15", "--max-time", "180",
            "--output", downloaded, url)
        if hashlib.sha256(downloaded.read_bytes()).hexdigest() != sha256:
            raise ValueError(f"Checksum mismatch for {package.name}.")
        downloaded.replace(package)
    return package


def prepare_archive_tools(cache, tools):
    hatch = tools / "hatchzip"
    hatch.mkdir(parents=True)
    release = fetch_verified(
        cache, "https://github.com/xevrion/hatchzip/releases/download/v0.2.0/hatchzip-x86_64-windows.zip",
        "ee494b3464aa1123de98100ea39e915c0681e8d4501a868daaac2eed7468d310",
    )
    with ZipFile(release) as archive:
        written = set()
        for entry in archive.infolist():
            name = Path(entry.filename).name
            if entry.is_dir() or not (name.lower() == "hatchzip.exe" or
                                      name.lower().startswith(("license", "copying", "notice"))):
                continue
            if name.lower() in written:
                raise ValueError(f"Duplicate release member: {name}")
            written.add(name.lower())
            (hatch / name).write_bytes(archive.read(entry))
    required_file(hatch / "hatchzip.exe")
    run(hatch / "hatchzip.exe", "--version")

    portable = fetch_verified(
        cache, "https://www.python.org/ftp/python/3.12.10/python-3.12.10-embed-amd64.zip",
        "4acbed6dd1c744b0376e3b1cf57ce906f9dc9e95e68824584c8099a63025a3c3",
    )
    ratarmount = tools / "ratarmount"
    with ZipFile(portable) as archive:
        archive.extractall(ratarmount)
    (ratarmount / "python312._pth").write_text(
        "python312.zip\n.\nLib/site-packages\nimport site\n", encoding="utf-8",
    )
    run(sys.executable, "-m", "pip", "--disable-pip-version-check",
        "install", "--only-binary=:all:", "--platform", "win_amd64", "--python-version", "3.12",
        "--target", ratarmount / "Lib/site-packages", "ratarmountcore[gzip,bzip2,xz]==0.11.1",
        "rapidgzip==0.15.2", "indexed_gzip==1.10.3", "python-xz==0.4.0")
    shutil.copy2(ROOT / "third-party/ratarmount/LICENSE", ratarmount / "LICENSE.ratarmount")
    run(ratarmount / "python.exe", "-I", "-c",
        "from ratarmountcore.mountsource.factory import open_mount_source")


def prepare_tools(cache, tools, extractor):
    package = fetch_verified(
        cache, f"https://github.com/mcmilk/7-Zip-zstd/releases/download/{ZS_TAG}/{ZS_ASSET}", ZS_SHA256,
    )
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        stage = Path(tmp)
        run(extractor, "x", "-y", f"-o{stage}", package, "7z.exe", "7z.dll", "7zFM.exe", "7zG.exe",
            "License.txt", "History.txt", "readme.txt")
        seven_root = tools / "7zip"
        seven_root.mkdir(parents=True)
        for name in ("7z.exe", "7z.dll", "7zFM.exe", "7zG.exe", "License.txt", "History.txt", "readme.txt"):
            shutil.copy2(required_file(stage / name), seven_root / name)

    rhash = ROOT / "PC/third_party/RHash"
    c_dir = rhash / "librhash"
    checksum_tools = tools / "checksum"
    checksum_tools.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        compile_dir = Path(tmp)
        shutil.copytree(c_dir, compile_dir, dirs_exist_ok=True)
        c_files = sorted(p.name for p in compile_dir.glob("*.c") if p.name not in {"test_lib.c", "test_utils.c"})
        run("gcc", "-shared", "-O2", "-std=c99", "-DRHASH_EXPORTS", "-DRHASH_XVERSION=0x010407",
            "-I", ".", "-o", "librhash.dll", *c_files, "-lws2_32", cwd=compile_dir)
        shutil.copy2(compile_dir / "librhash.dll", checksum_tools / "librhash.dll")
    shutil.copy2(rhash / "COPYING", checksum_tools / "COPYING")

    android = ROOT / "android/android/project"
    source = android / "src"
    enc_core = required_file(android / "libs/enc-core.jar")
    enc_tools = tools / "enc"
    enc_tools.mkdir()
    core = source / "com/wushizip/core"
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        classes = Path(tmp)
        run(java_tool("javac.exe"), "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
            "-cp", enc_core, "-d", classes,
            *(core / name for name in (
                "ZipEncoder.java", "ZipDirectory.java", "ZipTranscoder.java", "PeaPasswordProbe.java",
            )), source / "sse/org/bouncycastle/crypto/digests/WhirlpoolDigest.java")
        run(java_tool("jar.exe"), "cf", enc_tools / "ZipEncoder.jar", "-C", classes, ".")
    shutil.copy2(enc_core, enc_tools / enc_core.name)


def publish(project, output, intermediate, env, *properties):
    run("dotnet", "publish", project, "--configuration", "Release", "--runtime", "win-x64",
        "--self-contained", "true", "--output", output,
        "-p:PublishSingleFile=true", "-p:IncludeNativeLibrariesForSelfExtract=true",
        "-p:EnableCompressionInSingleFile=true", "-p:DebugType=None", "-p:NuGetAudit=false",
        f"-p:BaseIntermediateOutputPath={intermediate.as_posix()}/",
        f"-p:BaseOutputPath={intermediate.with_name(intermediate.name + '-bin').as_posix()}/",
        *properties, env=env)


def build(output, extractor, proxy):
    cache = ARTIFACTS / "dependencies"
    cache.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    if proxy:
        env.update(HTTP_PROXY=proxy, HTTPS_PROXY=proxy, NO_PROXY="")
        os.environ.update(HTTP_PROXY=proxy, HTTPS_PROXY=proxy, NO_PROXY="")
    env.update(DOTNET_CLI_TELEMETRY_OPTOUT="1", NUGET_PACKAGES=str(cache / "nuget"))
    output.mkdir(parents=True, exist_ok=True)
    app_output = output / "app"
    installer_output = output / "installer"
    if app_output.exists() or installer_output.exists():
        raise FileExistsError("Choose a new output directory for this build.")

    with tempfile.TemporaryDirectory(dir=ARTIFACTS, prefix="windows-build-") as temp:
        stage = Path(temp)
        tools = stage / "tools"
        prepare_tools(cache, tools, extractor)
        prepare_archive_tools(cache, tools)
        app = stage / "app"
        publish(ROOT / "PC/WushiZip.csproj", app, stage / "pc-obj", env,
                f"-p:WushiZipToolsDir={tools}")
        required_file(app / "wushiZIP.exe")
        for name in ("7zip/7z.exe", "7zip/7z.dll", "checksum/librhash.dll", "enc/ZipEncoder.jar"):
            required_file(app / "tools" / name)

        for name in ("hatchzip/hatchzip.exe", "ratarmount/python.exe", "ratarmount/ratarmount_bridge.py"):
            required_file(app / "tools" / name)
        run(app / "tools/ratarmount/python.exe", "-I", "-c",
            "from ratarmountcore.mountsource.factory import open_mount_source")

        framework = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
        uninstaller = app / "wushiZIP-卸载程序.exe"
        run(required_file(framework), "/nologo", "/target:winexe", "/optimize+",
            "/reference:System.Windows.Forms.dll", "/reference:System.Core.dll",
            f"/out:{uninstaller}", ROOT / "installer/LegacyUninstaller.cs")
        payload = stage / "payload.zip"
        with ZipFile(payload, "w", ZIP_DEFLATED) as archive:
            for file in sorted(app.rglob("*")):
                if file.is_file():
                    archive.write(file, file.relative_to(app).as_posix())
        installer = stage / "installer"
        publish(ROOT / "installer/Setup.csproj", installer, stage / "installer-obj", env,
                f"-p:InstallerPayload={payload}")
        setup = required_file(installer / "wushiZIP-Setup.exe")
        if set(installer.iterdir()) != {setup}:
            raise RuntimeError("The installer publish directory has unexpected companion files.")
        shutil.move(app, app_output)
        shutil.move(installer, installer_output)
    print(f"Windows app: {app_output / 'wushiZIP.exe'}")
    print(f"Windows installer: {installer_output / 'wushiZIP-Setup.exe'}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ARTIFACTS / "windows")
    parser.add_argument("--extractor", type=Path, help="Existing 7z.exe used to unpack the pinned 7-Zip ZS release")
    parser.add_argument("--proxy", help="HTTP proxy for dependency downloads and NuGet")
    args = parser.parse_args()
    build(args.output.resolve(), required_file(args.extractor.resolve()) if args.extractor else installed_7zip(),
          args.proxy)


if __name__ == "__main__":
    main()
