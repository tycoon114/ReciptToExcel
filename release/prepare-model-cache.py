from pathlib import Path
import ctypes,os,json,hashlib,shutil,uuid
root=Path(__file__).resolve().parent
manifest=json.loads((root/'models-manifest.json').read_text(encoding='utf-8'))
def short(p):
    buf=ctypes.create_unicode_buffer(32768)
    n=ctypes.windll.kernel32.GetShortPathNameW(str(p),buf,len(buf))
    return buf.value if 0<n<len(buf) else str(p)
def valid(p):
    return p.is_file() and hashlib.sha256(p.read_bytes()).hexdigest()==digest
source=root/'models'
for name,digest in manifest.items():
    if not valid(source/name):raise RuntimeError('Bundled model missing or damaged: '+name)
alias=short(source)
if alias.isascii():print(alias);raise SystemExit(0)
tag=hashlib.sha256(json.dumps(manifest,sort_keys=True).encode()).hexdigest()[:16]
cache=Path(os.environ.get('LOCALAPPDATA',os.environ['TEMP']))/'ReceiptToExcel'/'ocr-models'/tag
cache.mkdir(parents=True,exist_ok=True)
alias=short(cache)
if not alias.isascii():raise RuntimeError('Model cache needs an ASCII path. Extract the ZIP into C:/ReceiptToExcel and retry.')
for name,digest in manifest.items():
    target=cache/name
    if valid(target):continue
    target.parent.mkdir(parents=True,exist_ok=True)
    temp=target.with_name(target.name+'.'+uuid.uuid4().hex+'.tmp')
    try:
        shutil.copyfile(source/name,temp)
        if not valid(temp):raise RuntimeError('Model copy verification failed: '+name)
        os.replace(temp,target)
    finally:
        if temp.exists():temp.unlink()
print(alias)
