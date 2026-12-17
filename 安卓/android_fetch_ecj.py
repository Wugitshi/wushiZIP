from pathlib import Path
import urllib.request
root=Path(__file__).resolve().parent/'android'/'deps';root.mkdir(parents=True,exist_ok=True)
file=root/'ecj-3.38.0.jar'
if not file.exists():
    with urllib.request.urlopen('https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar',timeout=60) as response:file.write_bytes(response.read())
print(file,file.stat().st_size)
