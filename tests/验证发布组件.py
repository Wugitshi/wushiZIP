from pathlib import Path
import argparse, hashlib, json, os, struct, subprocess, sys, zipfile
sys.stdout.reconfigure(encoding='utf-8')
workspace=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser();parser.add_argument('--build-dir',type=Path,required=True);args=parser.parse_args()
root=workspace/'缓存/验证/1.4.0';root.mkdir(parents=True,exist_ok=True)
records=[]
def check(name,action):
    try:detail=action();records.append({'name':name,'passed':True,'detail':detail});print('PASS',name)
    except Exception as error:records.append({'name':name,'passed':False,'error':str(error)});print('FAIL',name,str(error))
apk=args.build_dir/'wushiZIP-1.4.0-arm64.apk'
def native():
    details=[]
    with zipfile.ZipFile(apk) as archive:
        for file in sorted((workspace/'源代码/安卓/android/project/libs/arm64-v8a').glob('*.so')):
            data=file.read_bytes();assert archive.read('lib/arm64-v8a/'+file.name)==data
            assert data[:6]==b'\x7fELF\x02\x01';assert struct.unpack_from('<HH',data,16)==(3,183)
            phoff=struct.unpack_from('<Q',data,32)[0];size,count=struct.unpack_from('<HH',data,54);loads=[]
            for index in range(count):
                entry=struct.unpack_from('<IIQQQQQQ',data,phoff+index*size)
                if entry[0]==1:assert entry[7]>=16384 and entry[2]%16384==entry[3]%16384;loads.append(entry[7])
                if entry[0]==0x6474e551:assert not entry[1]&1
            assert loads;details.append({'name':file.name,'alignment':loads,'bytes':len(data)})
    return details
check('APK-ARM64-PIE-16KiB-and-native-source-match',native)
ffmpeg=Path(r'D:\ffmpeg\ffmpeg-2025-09-18-git-c373636f55-full_build\bin\ffmpeg.exe')
def media():
    files=sorted((workspace/'缓存/验证/安卓1.4.0/测试').glob('pack-*/output.*'),key=lambda p:p.stat().st_mtime,reverse=True)
    videos={}
    for file in files:
        if file.suffix in {'.mp4','.mkv'}:
            # Apate is intentionally a camouflage container rather than a playable video.
            if file.suffix=='.mp4':
                with file.open('rb') as source:source.seek(-4,2);mask=int.from_bytes(source.read(4),'little')
                if mask==32:continue
            if file.suffix not in videos:videos[file.suffix]=file
    assert len(videos)==2
    for file in videos.values():subprocess.run([str(ffmpeg),'-v','error','-i',str(file),'-map','0:v:0','-f','framemd5','-'],capture_output=True,check=True,timeout=30)
    return [str(p.relative_to(workspace)) for p in videos.values()]
check('Android-MP4-MKV-video-decodes',media)
def sfx():
    file=max(root.glob('pack-*/output.exe'),key=lambda p:p.stat().st_mtime)
    output=root/'真实自解压';output.mkdir(exist_ok=True)
    result=subprocess.run([str(file),'-y','-p中文_日本語密码','-o'+str(output)],capture_output=True,timeout=30,creationflags=subprocess.CREATE_NO_WINDOW)
    assert result.returncode==0,'SFX exit '+str(result.returncode)
    expected=next(p for p in root.glob('input-*/中文_日本語.bin') if p.stat().st_size==65543)
    digest=hashlib.sha256(expected.read_bytes()).digest()
    assert any(hashlib.sha256(p.read_bytes()).digest()==digest for p in output.rglob('*') if p.is_file()),'SFX decoded bytes differ'
    return {'archive':str(file.relative_to(workspace)),'executed':True}
check('Windows-SFX-executed-with-ZSTD-Unicode-encryption',sfx)
report={'passed':sum(x['passed'] for x in records),'total':len(records),'tests':records}
(root/'发布组件回归.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
sys.exit(0 if report['passed']==report['total'] else 1)
