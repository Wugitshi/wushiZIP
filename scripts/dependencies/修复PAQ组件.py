from pathlib import Path
import subprocess,sys,concurrent.futures
sys.stdout.reconfigure(encoding='utf-8')
workspace=Path(__file__).resolve().parents[3]
third=Path(__file__).resolve().parents[2]/'third-party'
temporary=r'''
// wushiZIP: use exclusive temporary files in the job working directory.
#include <fcntl.h>
#include <sys/stat.h>
#ifdef _WIN32
#include <io.h>
#else
#include <unistd.h>
#endif
static FILE* wushi_tmpfile() {
  static unsigned counter=0;
  for (unsigned attempt=0;attempt<10000;++attempt) {
    char name[80]; sprintf(name,".wushizip-paq-%u.tmp",counter++);
#ifdef _WIN32
    int fd=_open(name,_O_CREAT|_O_EXCL|_O_RDWR|_O_BINARY,_S_IREAD|_S_IWRITE);
    if(fd>=0)return _fdopen(fd,"w+b");
#else
    int fd=open(name,O_CREAT|O_EXCL|O_RDWR,0600);
    if(fd>=0)return fdopen(fd,"w+b");
#endif
  }
  return 0;
}
'''
for name in ['paq8f','paq8l','paq8o','paq8jd']:
    file=third/name/(name+'.cpp');source=file.read_text(encoding='latin1')
    if 'wushi_tmpfile' not in source:
        at=source.index('// 8, 16, 32 bit unsigned types') if '// 8, 16, 32 bit unsigned types' in source else source.index('typedef unsigned char')
        source=source[:at]+temporary+source[at:];source=source.replace('tmpfile();','wushi_tmpfile();')
    source=source.replace('int Mixer::p(', 'int p(')
    file.write_text(source,encoding='latin1')
file=third/'lpaq5/lpaq5.cpp';source=file.read_text(encoding='latin1');source=source.replace('#include <stdio.h>','#include <stdio.h>\n#include <stdint.h>').replace('(U32)t','(uintptr_t)t');file.write_text(source,encoding='latin1')
cache=workspace/'缓存/构建/PAQ修复';cache.mkdir(parents=True,exist_ok=True)
def compile(name):
    source=third/name/(name+'.cpp');output=cache/(name+'.exe')
    result=subprocess.run([r'C:\Strawberry\c\bin\g++.exe','-O2','-DNOASM','-DWINDOWS','-std=gnu++11','-fpermissive','-static','-o',str(output),str(source)],cwd=source.parent,capture_output=True,text=True,encoding='utf-8',errors='replace')
    (cache/(name+'.txt')).write_text(result.stdout+result.stderr,encoding='utf-8')
    if result.returncode==0:(workspace/'PC/tools/peazip/res/bin/paq'/output.name).write_bytes(output.read_bytes())
    return name,result.returncode,result.stderr[-800:] if result.returncode else output.stat().st_size
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
    for result in pool.map(compile,['paq8f','paq8l','paq8o','paq8jd']):print(result)
