import sys, zipfile, os, json

# usage: python pack_apk.py base.apk out.apk spec.json
base, out, spec = sys.argv[1], sys.argv[2], json.load(open(sys.argv[3], encoding='utf-8'))
if os.path.exists(out):
    os.remove(out)
zin = zipfile.ZipFile(base)
zout = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=4)
for item in zin.infolist():
    if item.filename.startswith('META-INF/'):
        continue
    data = zin.read(item.filename)
    zout.writestr(item, data)
zin.close()
dexdir = spec.get('dex_dir')
if dexdir:
    for fn in sorted(os.listdir(dexdir)):
        if fn.endswith('.dex') and fn.startswith('classes'):
            zout.write(os.path.join(dexdir, fn), fn, zipfile.ZIP_DEFLATED, compresslevel=4)
for dest, src in (spec.get('libs') or {}).items():
    zout.write(src, dest, zipfile.ZIP_DEFLATED, compresslevel=3)
assets = spec.get('assets')
if assets and os.path.isdir(assets):
    for root, dirs, files in os.walk(assets):
        for f in files:
            p = os.path.join(root, f)
            rel = os.path.relpath(p, assets).replace('\\', '/')
            zout.write(p, 'assets/' + rel, zipfile.ZIP_DEFLATED, compresslevel=4)
zout.close()
print('packed', out, os.path.getsize(out))