#!/usr/bin/env python3
"""Prepare upstream source archives, build recipes, license texts and notices.

Run after prepare_runtime.py. Only packages in the final binary manifest are
included. No local Android data, credentials, prompts or build logs are copied.
"""
import hashlib
import io
import json
import pathlib
import re
import shutil
import subprocess
import tarfile
import zipfile
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlparse

ROOT=pathlib.Path(__file__).resolve().parents[1]
CACHE=ROOT/'runtime-cache'
OUT=ROOT/'dist/corresponding-source'
ASSETS=ROOT/'app/src/main/assets/licenses'
LOCK=json.loads((ROOT/'runtime-lock.json').read_text())
TREE=json.loads((CACHE/'source-tree.json').read_text())
MANIFEST=json.loads((ROOT/'app/src/main/assets/runtime-manifest.json').read_text())
NAMES=sorted({item['package'] for item in MANIFEST})
OUT.mkdir(parents=True,exist_ok=True)
(OUT/'upstream').mkdir(exist_ok=True)
(OUT/'termux-build').mkdir(exist_ok=True)
license_dir=ASSETS/'texts'
license_dir.mkdir(exist_ok=True)

def fetch(url,path,checksum=None,blob=None):
    path.parent.mkdir(parents=True,exist_ok=True)
    if not path.exists() or (checksum and hashlib.sha256(path.read_bytes()).hexdigest()!=checksum):
        temp=path.with_suffix(path.suffix+'.part')
        subprocess.run(['curl','-fsSL','--retry','3','--max-time','300',url,'-o',str(temp)],check=True)
        temp.replace(path)
    data=path.read_bytes()
    if checksum and hashlib.sha256(data).hexdigest()!=checksum: raise RuntimeError('Source SHA-256 mismatch: '+path.name)
    if blob and hashlib.sha1(b'blob '+str(len(data)).encode()+b'\0'+data).hexdigest()!=blob: raise RuntimeError('Recipe Git blob mismatch: '+path.name)
    return data

def field(recipe,key):
    match=re.search(r'^'+re.escape(key)+r'=(.*)$',recipe,re.M)
    if not match: return ''
    return match.group(1).strip().strip('"')

def source_entries(name,recipe):
    if name=='libandroid-support':
        return [
            ('https://github.com/termux/libandroid-support/archive/refs/tags/v29.tar.gz','8f74ce0f9cf70ec29f548696c248cac0ba560a2d8916a0fe1cf9316d5f167a80','libandroid-support-29.tar.gz'),
            ('https://github.com/termux/wcwidth/archive/refs/tags/v4.tar.gz','08489e00f797ffb3b71f9c1894c83e5ebe12c90a2ee0e1f9dc7c6eb29a2ff1a8','wcwidth-4.tar.gz')]
    version=field(recipe,'TERMUX_PKG_VERSION')
    url=field(recipe,'TERMUX_PKG_SRCURL')
    url=url.replace('${TERMUX_PKG_VERSION%.*}',version.rsplit('.',1)[0]).replace('${TERMUX_PKG_VERSION:2}',version[2:])
    url=url.replace('${TERMUX_PKG_VERSION}',version).replace('$TERMUX_PKG_VERSION',version)
    assert url.startswith('https://') and '$' not in url and not url.startswith('https://('),name+': unresolved source URL'
    checksum=field(recipe,'TERMUX_PKG_SHA256')
    assert re.fullmatch('[a-f0-9]{64}',checksum),name+': unresolved source checksum'
    filename=name+'-'+urlparse(url).path.rsplit('/',1)[-1]
    return [(url,checksum,filename)]

def root_licenses(name,path):
    entries=[]
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as archive:
            for info in archive.infolist():
                parts=pathlib.PurePosixPath(info.filename).parts
                if not info.is_dir() and len(parts)<=3 and re.match(r'^(COPYING|LICENSE|LICENCE|COPYRIGHT|NOTICE)([._-].*)?$',parts[-1],re.I) and info.file_size<500000:
                    entries.append((info.filename,archive.read(info)))
    else:
        with tarfile.open(path) as archive:
            for info in archive:
                parts=pathlib.PurePosixPath(info.name).parts
                if info.isfile() and len(parts)<=3 and re.match(r'^(COPYING|LICENSE|LICENCE|COPYRIGHT|NOTICE)([._-].*)?$',parts[-1],re.I) and info.size<500000:
                    entries.append((info.name,archive.extractfile(info).read()))
    texts=[]
    for original,data in entries:
        destination=license_dir/(name+'--'+original.replace('/','--'))
        destination.write_bytes(data)
        texts.append(destination.relative_to(ASSETS).as_posix())
    return texts

def collect(name):
    recipe=(ASSETS/(name+'-source.txt')).read_text()
    items=[]; texts=[]
    for url,checksum,filename in source_entries(name,recipe):
        data=fetch(url,OUT/'upstream'/filename,checksum)
        texts+=root_licenses(name,OUT/'upstream'/filename)
        items.append({'url':url,'file':'upstream/'+filename,'sha256':checksum})
    shipped_licenses={'dtc':'GPL-2.0-or-later OR BSD-2-Clause (libfdt)',
        'libtalloc':'LGPL-3.0-or-later (talloc library)',
        'proot':'GPL-2.0-or-later; linked talloc is LGPL-3.0-or-later',
        'glib':'LGPL-2.1-or-later','libiconv':'LGPL-2.1-or-later (library)',
        'qemu-common':'GPL-2.0 (QEMU); firmware separately licensed'}
    return {'package':name,'binaryVersion':LOCK['packages'][name]['Version'],
        'declaredPackageLicense':field(recipe,'TERMUX_PKG_LICENSE'),
        'shippedComponentLicense':shipped_licenses.get(name,field(recipe,'TERMUX_PKG_LICENSE')),
        'homepage':field(recipe,'TERMUX_PKG_HOMEPAGE'),'sources':items,'licenseFiles':texts}

with ThreadPoolExecutor(max_workers=5) as pool:
    records=list(pool.map(collect,NAMES))

# Carry every patch/helper from each package builder, not just upstream URLs.
builders=set()
for name in NAMES:
    direct='packages/'+name+'/build.sh'
    paths=[e['path'] for e in TREE['tree']]
    if direct in paths: builders.add('packages/'+name+'/')
    else:
        sub=next(p for p in paths if p.endswith('/'+name+'.subpackage.sh'))
        builders.add(sub.rsplit('/',1)[0]+'/')
entries=[e for e in TREE['tree'] if e['type']=='blob' and (
    any(e['path'].startswith(prefix) for prefix in builders)
    or e['path'].startswith(('scripts/','ndk-patches/'))
    or e['path'] in ('build-package.sh','clean.sh','LICENSE.md'))]
def recipe_file(entry):
    fetch('https://raw.githubusercontent.com/termux/termux-packages/'+TREE['sha']+'/'+entry['path'],OUT/'termux-build'/entry['path'],blob=entry['sha'])
with ThreadPoolExecutor(max_workers=6) as pool: list(pool.map(recipe_file,entries))
for root_file in ('LICENSE.md',):
    entry=next((e for e in TREE['tree'] if e['path']==root_file),None)
    if entry: recipe_file(entry)

snapshot={'repository':'https://github.com/termux/termux-packages','git_tree':TREE['sha'],'files':entries}
(ROOT/'third_party/termux-runtime-snapshot.json').write_text(json.dumps(snapshot,indent=2)+'\n')
source_lock={'qemuProfile':'server-minimal','termuxGitTree':TREE['sha'],'components':records}
(ROOT/'third_party/runtime-source-lock.json').write_text(json.dumps(source_lock,indent=2)+'\n')
(OUT/'source-lock.json').write_text(json.dumps(source_lock,indent=2)+'\n')
for relative in ('scripts','third_party'):
    shutil.copytree(ROOT/relative,OUT/relative,dirs_exist_ok=True)
shutil.copy2(ROOT/'runtime-lock.json',OUT/'runtime-lock.json')
shutil.copytree(ASSETS,OUT/'licenses',dirs_exist_ok=True)
(OUT/'README.txt').write_text('PhoneServer corresponding source\n\nUpstream archives are included under upstream/, with SHA-256 and original URLs in source-lock.json.\nTermux package build recipes, patches and helper files are under termux-build/.\nThe server-only QEMU build script and local changes are included under scripts/ and third_party/qemu-android/.\nOriginal app source is available from https://github.com/kkt9102/android_server_app at the release tag.\nBuild requirements: Python 3.10+, curl, patch, pkg-config, Android NDK r27, and the pinned Python build requirements.\nQEMU: python3 scripts/build_qemu_minimal.py\nOther libraries/PRoot: use the included Termux recipes with the Termux build environment and corresponding upstream archives.\nAll third-party components retain their original licenses. The app MIT license does not relicense them.\n')

lines=['# Third-party notices','',
    'PhoneServer original application code is MIT. Bundled programs, libraries and firmware retain the licenses below. They are not all MIT.','',
    'QEMU and PRoot run as separate executable programs. Source archives, build recipes and local changes accompany each binary release as a corresponding-source asset.','',
    'Package-level labels may cover tools not shipped in this APK. Original per-file license texts and corresponding source take precedence.','',
    '| Component | Version | Shipped component license | Source |','|---|---|---|---|']
for item in records:
    lines.append('| '+item['package']+' | '+item['binaryVersion']+' | '+item['shippedComponentLicense']+' | [upstream]('+item['homepage']+') |')
lines+=['','## Additional bundled components','',
    '- xterm.js 5.5.0: MIT; notice in app/src/main/assets/terminal/LICENSE-xterm.',
    '- AndroidX, Kotlin standard library, Apache Commons libraries: Apache-2.0 (see Maven dependency notices).',
    '- Gradle wrapper: Apache-2.0.',
    '- QEMU EDK II firmware is separately licensed; full bundled notices are provided in firmware/edk2-licenses.txt.',
    '- Ubuntu is downloaded from Canonical during installation and retains its package-specific licenses; it is not included in the APK.',
    '- Test-only SSHJ, Bouncy Castle, JUnit and AndroidX Test are build/test dependencies and are not included in the application APK.','',
    'No AGPL Berkeley DB, JACK, SPICE, PulseAudio or GStreamer is included in the server-minimal runtime.','',
    'See third_party/runtime-source-lock.json for exact source URLs and archive hashes. Full upstream license texts are included in the APK assets and the corresponding-source release archive.']
notice='\n'.join(lines)+'\n'
(ROOT/'THIRD_PARTY_NOTICES.md').write_text(notice)
shutil.copy2(ROOT/'LICENSE',ASSETS/'PhoneServer-MIT.txt')
full=[notice,'\n\n===== xterm.js =====\n',(ROOT/'app/src/main/assets/terminal/LICENSE-xterm').read_text()]
for extra in ('PhoneServer-MIT.txt','Apache-2.0.txt','GPL-3.0.txt','LGPL-3.0.txt','LGPL-2.1.txt'):
    path=ASSETS/extra
    if path.exists(): full+=['\n\n===== '+extra+' =====\n',path.read_text()]
if (ROOT/'third_party/maven-notices.md').exists():
    full+=['\n\n', (ROOT/'third_party/maven-notices.md').read_text()]
for path in sorted((ASSETS/'maven-texts').glob('*')):
    full+=['\n\n===== '+path.name+' =====\n',path.read_text(errors='replace')]
for path in sorted(license_dir.iterdir()):
    full+=['\n\n===== '+path.name+' =====\n',path.read_text(errors='replace')]
firmware=ROOT/'app/src/main/assets/firmware/edk2-licenses.txt'
if firmware.exists(): full+=['\n\n===== EDK II firmware =====\n',firmware.read_text(errors='replace')]
(ASSETS/'THIRD_PARTY_NOTICES.txt').write_text(''.join(full))
shutil.copy2(ROOT/'THIRD_PARTY_NOTICES.md',OUT/'THIRD_PARTY_NOTICES.md')
shutil.copytree(ASSETS,OUT/'licenses',dirs_exist_ok=True)
print('Corresponding source prepared:',len(records),'packages')
