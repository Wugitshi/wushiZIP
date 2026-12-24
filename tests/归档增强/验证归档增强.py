"""Real storage tests, using only generated archives. Never reads user archives."""
from pathlib import Path
import ctypes,gzip,hashlib,io,json,os,shutil,subprocess,sys,tarfile,time,uuid,zipfile

sys.stdout.reconfigure(encoding='utf-8')
root=Path(__file__).resolve().parents[2]
scratch=root/'artifacts'/('归档增强-'+uuid.uuid4().hex)
scratch.mkdir(parents=True)
tool=root/'artifacts/windows/app/tools/hatchzip/hatchzip.exe'
python=root/'artifacts/windows/app/tools/ratarmount/python.exe'
bridge=root/'PC/ratarmount_bridge.py'
env=os.environ.copy();env['HATCHZIP_STATE_DIR']=str(scratch/'state');env['LOCALAPPDATA']=str(scratch/'profile')
checks=[];commands=[]

def check(value,label,detail=None):
    checks.append(dict(name=label,passed=bool(value),detail=detail))
    print(('PASS ' if value else 'FAIL ')+label,flush=True)
    if not value:raise AssertionError(label)

def run(arguments,input='\n',codes=(0,)):
    result=subprocess.run(list(map(str,arguments)),input=input,text=True,capture_output=True,encoding='utf-8',errors='replace',env=env,timeout=180)
    commands.append(dict(args=list(map(str,arguments)),code=result.returncode,stdout=result.stdout[-16000:],stderr=result.stderr[-16000:]))
    if result.returncode not in codes:raise AssertionError('Command failed: '+str(arguments)+'\n'+result.stderr)
    return result

def contents(folder,expected):
    for name,data in expected.items():
        path=folder/name
        if not path.is_file() or path.read_bytes()!=data:return False
    return True

def make_zip(name,count=8,size=256*1024):
    p=scratch/name
    # Keep source bytes for a byte-for-byte comparison; no password guessing.
    seed=os.urandom(size)
    files={f'目录/文件-{i:03}.bin':seed+str(i).encode() for i in range(count)}
    files['日本語.txt']='中文与日本語'.encode()
    files['empty.txt']=b''
    with zipfile.ZipFile(p,'w',compression=zipfile.ZIP_STORED) as archive:
        for key,data in files.items():archive.writestr(key,data)
    return p,files

def hatch(p,out,*extra):
    return [tool,'extract',p,'-o',out,'--yes','--keep-free','16MB',*['--password=' if value=='--password-stdin' else value for value in extra]]

def crash(p,out):
    def allocated():
        high=ctypes.c_ulong()
        function=ctypes.windll.kernel32.GetCompressedFileSizeW
        function.argtypes=[ctypes.c_wchar_p,ctypes.POINTER(ctypes.c_ulong)]
        function.restype=ctypes.c_ulong
        low=function(str(p),ctypes.byref(high))
        return high.value*2**32+low
    size=p.stat().st_size;allocation=allocated()
    log=(out.parent/(out.name+'-crash.log')).open('w',encoding='utf-8')
    arguments=hatch(p,out,'--password-stdin')
    # Leave only a small working budget in the planner, forcing durable
    # intermediate commits while the drive itself still has ample space.
    arguments[arguments.index('--keep-free')+1]=str(shutil.disk_usage(scratch).free-12*1024*1024)+'B'
    process=subprocess.Popen(list(map(str,arguments)),stdin=subprocess.PIPE,stdout=log,stderr=log,env=env)
    process.stdin.write(b'\n');process.stdin.close()
    killed=False;after=None
    try:
        deadline=time.monotonic()+90
        while process.poll() is None and time.monotonic()<deadline:
            try:after=allocated()
            except FileNotFoundError:after=0
            if 0<after<allocation:
                process.kill();killed=True;break
            time.sleep(.002)
        if process.poll() is None:process.kill()
        process.wait(timeout=15)
    finally:log.close()
    check(killed,'Killed after real source space reclamation',dict(before=allocation,after=after,logical=size))
    check(any(p.parent.glob(p.name+'.hatchzip*')),'Journal remains after crash')

def rat(request,codes=(0,)):
    request.update(cache=str(scratch/'indexes'))
    result=run([python,'-I','-X','utf8',bridge],json.dumps(request)+'\n',codes)
    return json.loads(result.stdout)

try:
    p,files=make_zip('keep.zip');before=p.read_bytes();out=scratch/'keep'
    run(hatch(p,out,'--keep-archive','--password-stdin'))
    check(p.read_bytes()==before and contents(out,files),'Keep mode preserves source and output bytes')
    p,files=make_zip('reclaim.zip');out=scratch/'reclaim'
    run(hatch(p,out,'--password-stdin'))
    check((not p.exists() or p.stat().st_size==0) and contents(out,files),'Reclaim consumes source and preserves output bytes')
    p,files=make_zip('resume.zip',128,2*1024*1024);out=scratch/'resume'
    crash(p,out);run(hatch(p,out,'--password-stdin'))
    check(contents(out,files),'Resume after forced termination matches every source byte')
    check(not list(scratch.glob('resume.zip.hatchzip*')),'Resume removes completed sidecars')
    p,files=make_zip('restore.zip',128,2*1024*1024);out=scratch/'restore'
    crash(p,out);run([tool,'restore',p,'-o',out,'--password='])
    with zipfile.ZipFile(p) as archive:
        remainder={name:archive.read(name) for name in archive.namelist() if not name.endswith('/')}
    combined=dict(remainder)
    for name in files:
        if (out/name).is_file():combined[name]=(out/name).read_bytes()
    check(combined==files,'Restore leaves valid remaining archive plus intact extracted files')
    p,files=make_zip('broken.zip');data=p.read_bytes();central=data.index(b'PK\x01\x02');p.write_bytes(data[:central]);before=p.read_bytes();out=scratch/'salvage'
    run(hatch(p,out,'--salvage'),codes=(0,6))
    check(p.read_bytes()==before and contents(out,files),'Read-only salvage recovers truncated ZIP and preserves original')
    tar=scratch/'索引.tar';tar_files={'目录/中文.txt':'indexed 中文'.encode(),'日本語.txt':b'only selected','other.bin':os.urandom(1048576)}
    with tarfile.open(tar,'w') as archive:
        for name,data in tar_files.items():
            entry=tarfile.TarInfo(name);entry.size=len(data);archive.addfile(entry,io.BytesIO(data))
    before=tar.read_bytes()
    for suffix in ['.tar','.tar.gz','.tar.bz2','.tar.xz']:
        compressed=tar if suffix=='.tar' else scratch/('索引'+suffix)
        if compressed!=tar:
            mode={'.tar.gz':'w:gz','.tar.bz2':'w:bz2','.tar.xz':'w:xz'}[suffix]
            with tarfile.open(compressed,mode) as archive:
                for name,data in tar_files.items():
                    entry=tarfile.TarInfo(name);entry.size=len(data);archive.addfile(entry,io.BytesIO(data))
        listed=rat(dict(operation='list',archive=str(compressed)))['ok']
        check({row['path'] for row in listed}>={'目录','目录/中文.txt','日本語.txt'},'ratarmount lists Unicode '+suffix)
        indexes={str(p):p.stat().st_mtime_ns for p in (scratch/'indexes').glob('*.sqlite')}
        rat(dict(operation='list',archive=str(compressed)))
        check(all(Path(p).stat().st_mtime_ns==stamp for p,stamp in indexes.items()),'ratarmount reuses index '+suffix)
        output=scratch/('selected-'+suffix.replace('.',''));output.mkdir()
        rat(dict(operation='extract',archive=str(compressed),selected=['目录'],output=str(output)))
        check((output/'目录/中文.txt').read_bytes()==tar_files['目录/中文.txt'] and not (output/'other.bin').exists(),'ratarmount extracts only selected folder '+suffix)
    check(tar.read_bytes()==before,'Indexed browsing preserves TAR source')
    unsafe=scratch/'unsafe.tar'
    with tarfile.open(unsafe,'w') as archive:
        entry=tarfile.TarInfo('../outside.txt');entry.size=4;archive.addfile(entry,io.BytesIO(b'evil'))
    # ratarmount normalizes TAR names. Our output path validation still confines
    # such a virtual entry to the fresh destination, never its source path.
    rows=rat(dict(operation='list',archive=str(unsafe)))['ok']
    output=scratch/'normalized';output.mkdir()
    rat(dict(operation='extract',archive=str(unsafe),selected=[rows[0]['path']],output=str(output)))
    check(not (scratch/'outside.txt').exists() and (output/'outside.txt').read_bytes()==b'evil','Normalized traversal stays inside fresh output')
    link=scratch/'link.tar'
    with tarfile.open(link,'w') as archive:
        entry=tarfile.TarInfo('folder/link');entry.type=tarfile.SYMTYPE;entry.linkname='../../outside';archive.addfile(entry)
    output=scratch/'links';output.mkdir()
    check('error' in rat(dict(operation='extract',archive=str(link),selected=['folder'],output=str(output)),codes=(1,)) and not list(output.iterdir()),'Selected folder containing links refused before extraction')
finally:
    report=dict(passed=sum(c['passed'] for c in checks),total=len(checks),checks=checks,commands=commands,AndroidDeviceTested=False)
    (scratch/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
    print('REPORT',scratch/'report.json',flush=True)
