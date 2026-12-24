"""Build the full 7-Zip ZS console for Android ARM64 without global installs."""
from pathlib import Path
import hashlib,json,os,shutil,subprocess,sys,time

ROOT=Path(__file__).resolve().parent
WORK=ROOT.parent
ORIGINAL=WORK/'sources'/'7-Zip-zstd-master'
SOURCE=ROOT/'native'/'7-Zip-zstd'
SDK=ROOT/'sdk'
NDK=SDK/'android-ndk-r26b'
TARGET=ROOT/'project'/'libs'/'arm64-v8a'/'lib7zrunner.so'
REPORT=ROOT/'native-build-report.json'
LOG=ROOT/'native-build.log'

def fail(message,code=2):
    print(message,flush=True)
    raise SystemExit(code)

marker=SDK/'.extracted-android-ndk-r26b-windows'
if not marker.exists():
    fail('NDK r26b is not fully extracted yet; rerun after SDK download completes.')
toolchain=NDK/'toolchains'/'llvm'/'prebuilt'/'windows-x86_64'
make=NDK/'prebuilt'/'windows-x86_64'/'bin'/'make.exe'
clang=toolchain/'bin'/'clang.exe'
clangxx=toolchain/'bin'/'clang++.exe'
readelf=toolchain/'bin'/'llvm-readelf.exe'
strip=toolchain/'bin'/'llvm-strip.exe'
for binary in (make,clang,clangxx,readelf,strip):
    if not binary.exists():fail('Missing NDK build tool: '+str(binary))

SOURCE.parent.mkdir(parents=True,exist_ok=True)
if not (SOURCE/'.wushi-source-copy').exists():
    shutil.copytree(ORIGINAL,SOURCE,dirs_exist_ok=True)
    (SOURCE/'.wushi-source-copy').write_text(str(ORIGINAL),encoding='utf-8')
bundle=SOURCE/'CPP'/'7zip'/'Bundles'/'Alone2'
objects=bundle/'_android_arm64'
objects.mkdir(exist_ok=True)
TARGET.parent.mkdir(parents=True,exist_ok=True)
build_rules=bundle/'makefile.gcc'
rules=build_rules.read_text(encoding='utf-8')
marker_text='# wushiZIP Android hardware-only translation unit flags'
if marker_text not in rules:
    rules+='\n'+marker_text+'\n'
    for name in ('AesOpt','7zCrcOpt','XzCrc64Opt','Sha1Opt','Sha256Opt'):
        rules+=f'_android_arm64/{name}.o: CFLAGS += -march=armv8-a+crypto+crc\n'
    rules+='_android_arm64/Sha512Opt.o: CFLAGS += -march=armv8.2-a+crypto+crc+sha3\n'
    build_rules.write_text(rules,encoding='utf-8')
cpp_crypto_rule='_android_arm64/Aegis256.o: CXXFLAGS += -march=armv8-a+crypto+crc'
if cpp_crypto_rule not in rules:
    with build_rules.open('a',encoding='utf-8') as file:file.write('\n'+cpp_crypto_rule+'\n')

def slash(path):return Path(path).resolve().as_posix()
compiler=f'{slash(clang)} --target=aarch64-linux-android26 --sysroot={slash(toolchain/"sysroot")}'
compilerxx=f'{slash(clangxx)} --target=aarch64-linux-android26 --sysroot={slash(toolchain/"sysroot")}'
args=[str(make),'-f','makefile.gcc',f'-j{min(os.cpu_count() or 4,8)}',
      'IS_MINGW=','IS_ARM64=1','IS_X64=','IS_X86=','USE_ASM=',
      'USE_CLANG=1','MY_ARCH=','FLAGS_FLTO=','O=_android_arm64',
      'PROG=lib7zrunner.so',f'CC={compiler}',f'CXX={compilerxx}',
      'CFLAGS_WARN_WALL=-Wall -Wextra','CFLAGS_WARN=',
      'CFLAGS_BASE2=-fPIE','CXXFLAGS_BASE2=-fPIE',
      'CXX_STD_FLAGS=-std=c++17',
      'LDFLAGS=-pie -static-libstdc++ -Wl,-z,max-page-size=16384',
      'LFLAGS_NOEXECSTACK=-Wl,-z,noexecstack','LIB2=-ldl',
      'MY_MKDIR=mkdir','SHELL=cmd.exe']
env=os.environ.copy()
# CLI make assignments deliberately override Windows-host target detection.
# All temporary outputs remain in the native source copy, not in the upstream tree.
started=time.monotonic()
print('Building full Android ARM64 7-Zip ZS runner...',flush=True)
with LOG.open('w',encoding='utf-8') as log:
    process=subprocess.run(args,cwd=bundle,env=env,stdout=log,stderr=subprocess.STDOUT)
if process.returncode:
    lines=LOG.read_text(encoding='utf-8',errors='replace').splitlines()
    print('\n'.join(lines[-100:]),flush=True)
    fail('Native build failed; full log: '+str(LOG),process.returncode)
built=objects/'lib7zrunner.so'
if not built.exists():fail('Make succeeded but no runner was created.')
subprocess.run([str(strip),'--strip-unneeded',str(built)],check=True)
shutil.copy2(built,TARGET)
elf=subprocess.run([str(readelf),'-h','-l','-d',str(TARGET)],capture_output=True,text=True,encoding='utf-8',errors='replace',check=True)
(ROOT/'native-elf.txt').write_text(elf.stdout,encoding='utf-8')
text=elf.stdout
assert 'AArch64' in text,'Runner is not ARM64'
assert 'DYN' in text,'Runner is not a PIE ELF'
assert '/system/bin/linker64' in text,'Runner has no Android interpreter'
assert 'libc++_shared.so' not in text,'Runner unexpectedly requires a shared C++ runtime'
assert 'GNU_STACK' in text and ' RWE ' not in text,'Executable stack is not disabled'
load_lines=[line for line in text.splitlines() if line.strip().startswith('LOAD')]
assert load_lines and all(line.rstrip().endswith('0x4000') for line in load_lines),'ELF segments are not 16 KiB aligned'
object_names=sorted(file.stem for file in objects.glob('*.o'))
required=['7zHandler','ZipHandler','RarHandler','Rar5Handler','IsoHandler','TarHandler','WimHandler',
          'BrotliDecoder','Lz4Decoder','Lz5Decoder','LizardDecoder','ZstdDecoder','FastLzma2Decoder']
available=set(object_names)
# Some upstream decoder object names abbreviate the codec; record exact names,
# and use known registrations to prove the complete standalone link was built.
codec_groups={
    '7z':any(name=='7zHandler' for name in available),
    'ZIP':any(name=='ZipHandler' for name in available),
    'RAR/RAR5':all(name in available for name in ('RarHandler','Rar5Handler')),
    'ISO/TAR/WIM':all(name in available for name in ('IsoHandler','TarHandler','WimHandler')),
    'Brotli':all(name in available for name in ('BrotliDecoder','BrotliRegister','BrotliHandler')),
    'LZ4':all(name in available for name in ('Lz4Decoder','Lz4Register','Lz4Handler')),
    'LZ5':all(name in available for name in ('Lz5Decoder','Lz5Register','Lz5Handler')),
    'Lizard':all(name in available for name in ('LizardDecoder','LizardRegister','LizardHandler')),
    'Zstandard':any('Zstd' in name or 'ZSTD' in name for name in available),
    'FastLZMA2':any('FastLzma' in name or 'Flzma' in name for name in available),
}
assert all(codec_groups.values()),'Native codec group is missing: '+str(codec_groups)
manifest={
    'target':'Android ARM64, API 26+, PIE executable',
    'path':str(TARGET),'bytes':TARGET.stat().st_size,
    'sha256':hashlib.sha256(TARGET.read_bytes()).hexdigest(),
    'elapsedSeconds':round(time.monotonic()-started,1),
    'source':str(ORIGINAL),'sourceCopy':str(SOURCE),
    'ndk':'r26b / 26.1.10909125',
    'command':args,'verified':['ELF AArch64','PIE','Android linker64','static libc++','non-executable stack','16 KiB LOAD alignment'],
    'neededLibraries':['libdl.so','libm.so','libc.so'],
    'objectCount':len(object_names),'objectNames':object_names,'codecGroups':codec_groups,
    'hardwareOptimization':'AES/CRC/SHA optimized translation units use specific ISA flags; scalar code is ARMv8 baseline and runtime CPU dispatch remains enabled.',
    'note':'Windows cannot execute ARM64 Android ELF; runtime codec inventory requires Android/emulator execution.'
}
REPORT.write_text(json.dumps(manifest,indent=2),encoding='utf-8')
print('Native runner built:',TARGET,TARGET.stat().st_size,'bytes',flush=True)
print('ELF checks passed; report:',REPORT,flush=True)
