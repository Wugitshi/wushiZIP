# wushiZIP

[简体中文](README.md) · English

wushiZIP is an archive tool for Windows and Android. The Apple directory contains an experimental port. See the [Apple build notes](Apple/README.md).

## GitHub Actions

Open **Actions → Build wushiZIP → Run workflow**. The workflow also runs on pushes to `master` and on pull requests. The Windows job builds the application and standalone installer, then verifies installation and upgrades in an isolated directory. The Android job follows and produces an aligned, unsigned ARM64 APK. Download the packages from the run’s **Artifacts** section.

The Windows application is in [PC](PC/), the installer in [installer](installer/), and the Android application in [android](android/). The scripts in [scripts/release](scripts/release/) are intended for reproducing specific historical releases.

## Build dependencies

- **.NET packages** are restored through NuGet.
- **[HatchZip](https://github.com/xevrion/hatchzip)** provides the archive backend. The Windows build downloads and verifies a pinned CLI release. The Android build compiles the ARM64 native library from pinned source using Rust and the Android NDK.
- **Other build inputs** are prepared by GitHub Actions. The workflow fetches pinned Windows tools, builds RHash from source, and restores legacy Java and Android native inputs from the revision recorded in `scripts/build/build-inputs.json`, verifying them with SHA-256.

The source tree includes third-party source, licenses, icons, and regression fixtures.

## Archive tools

Browse archive contents, extract selected entries, resume extraction with HatchZip, or recover readable entries from a damaged ZIP while preserving the original. In-place space reclamation is off by default and can modify the source archive. Use a recoverable copy when testing it. Android storage permissions and in-place truncation still need on-device verification.

## Acknowledgements

Thanks to the maintainers and contributors whose work supports wushiZIP’s archive processing, checksum tools, and format compatibility.

### Archive processing and checksums

| Project | Role in wushiZIP |
| --- | --- |
| **[HatchZip](https://github.com/xevrion/hatchzip)** | Resumable extraction and optional space reclamation |
| **[7-Zip ZS](https://github.com/mcmilk/7-Zip-zstd)** | Compression, extraction, and archive browsing |
| **[PeaZip](https://github.com/peazip/PeaZip)** | Additional archive formats and companion backends |
| **[Ratarmount](https://github.com/mxmlnkn/ratarmount)** | Indexing TAR-family archives and reading selected entries on demand |
| **[RHash](https://github.com/rhash/RHash)** | File checksums on Windows |

### Format and desktop compatibility

| Project | Role in wushiZIP |
| --- | --- |
| **[SteganographierGUI](https://github.com/cenglin123/SteganographierGUI)** | Reference for steganographic file compatibility |
| **[Apate](https://github.com/rippod/apate)** | Reference for MP4 container compatibility |
| **[NanaZip](https://github.com/M2Team/NanaZip)** | Reference for Windows file manager and context-menu compatibility |

Component sources and licenses are documented in the [third-party directory](third-party/) and the individual component directories.
