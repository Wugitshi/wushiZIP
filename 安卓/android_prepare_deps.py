from pathlib import Path
import zipfile,shutil
root=Path(__file__).resolve().parent/'android'
deps=root/'project'/'libs';deps.mkdir(parents=True,exist_ok=True)
with zipfile.ZipFile(root/'enc-core.jar') as source,zipfile.ZipFile(deps/'enc-core.jar','w',zipfile.ZIP_DEFLATED) as dest:
    for name in source.namelist():
        if name.endswith('.class'):dest.writestr(name,source.read(name))
with zipfile.ZipFile(root/'enc-core.jar') as enc,zipfile.ZipFile(root/'deps'/'commons-compress-1.21.jar') as full,zipfile.ZipFile(deps/'compress-extra.jar','w',zipfile.ZIP_DEFLATED) as out:
    existing=set(enc.namelist())
    for name in full.namelist():
        if name.endswith('.class') and name not in existing:out.writestr(name,full.read(name))
shutil.copy2(root/'EncAdapter.java',root/'project'/'src'/'com'/'wushizip'/'core'/'EncAdapter.java')
print('Java dependencies prepared',flush=True)
