#!/usr/bin/env python3
"""Bundle Android engines at build time, never download host executables on device.

First run resolves Termux packages; subsequent runs use runtime-lock.json SHA256 pins.
Only ELF dependencies reachable from the three engines are shipped. Package sources
and versions are recorded for reproducible rebuilds and license compliance.
"""
import gzip
import hashlib
import io
import json
import pathlib
import re
import shutil
import struct
import subprocess
import tarfile

def clear_build_runpath(data):
    """Remove build-host paths from ELF dynamic metadata without changing code."""
    phoff=struct.unpack_from('<Q',data,32)[0]
    entsize,count=struct.unpack_from('<HH',data,54)
    segments=[struct.unpack_from('<IIQQQQQQ',data,phoff+i*entsize) for i in range(count)]
    dynamic=next((p for p in segments if p[0]==2),None)
    if dynamic is None: return data
    entries=[]
    for off in range(dynamic[2],dynamic[2]+dynamic[5],16):
        tag,value=struct.unpack_from('<QQ',data,off)
        if tag==0: break
        entries.append((tag,value))
    strva=next((value for tag,value in entries if tag==5),None)
    if strva is None: return data
    load=next(p for p in segments if p[0]==1 and p[3]<=strva<p[3]+p[5])
    base=load[2]+strva-load[3]
    for tag,value in entries:
        if tag in (15,29):
            start=base+value
            end=data.index(0,start)
            data[start:end]=b'\0'*(end-start)
    return data

ROOT = pathlib.Path(__file__).resolve().parents[1]
CACHE = ROOT / 'runtime-cache'
CACHE.mkdir(exist_ok=True)
BASE = 'https://packages.termux.dev/apt/termux-main/'
LOCK = ROOT / 'runtime-lock.json'
OUT = ROOT / 'app/src/main/jniLibs/arm64-v8a'
OUT.mkdir(parents=True, exist_ok=True)
FIRMWARE = ROOT / 'app/src/main/assets/firmware'
FIRMWARE.mkdir(parents=True, exist_ok=True)


def fetch(url, dest, checksum=None):
    if not dest.exists() or (checksum and hashlib.sha256(dest.read_bytes()).hexdigest() != checksum):
        temp = dest.with_suffix(dest.suffix + '.part')
        subprocess.run(['curl', '-fL', '--retry', '3', '--connect-timeout', '20', '--max-time', '300', url, '-o', str(temp)], check=True)
        if checksum and hashlib.sha256(temp.read_bytes()).hexdigest() != checksum:
            raise RuntimeError('체크섬 불일치: ' + dest.name)
        temp.replace(dest)
    return dest.read_bytes()


def ar_data(data):
    assert data[:8] == b'!<arch>\n'
    offset = 8
    while offset + 60 <= len(data):
        name = data[offset:offset+16].decode().strip().rstrip('/')
        size = int(data[offset+48:offset+58])
        content = data[offset+60:offset+60+size]
        if name.startswith('data.tar'):
            return content
        offset += 60 + size + size % 2
    raise RuntimeError('잘못된 deb 파일')


def elf_info(data):
    if data[:6] != b'\x7fELF\x02\x01' or len(data) < 64 or struct.unpack_from('<H',data,18)[0] != 183:
        return None
    phoff = struct.unpack_from('<Q', data, 32)[0]
    entsize, count = struct.unpack_from('<HH', data, 54)
    segments = [struct.unpack_from('<IIQQQQQQ', data, phoff + i*entsize) for i in range(count)]
    dyn = next((p for p in segments if p[0] == 2), None)
    if not dyn:
        return ([], [], None)
    entries = []
    for off in range(dyn[2], dyn[2]+dyn[5], 16):
        tag, value = struct.unpack_from('<QQ', data, off)
        if tag == 0: break
        entries.append((tag, value))
    strva = next((v for t, v in entries if t == 5), None)
    if strva is None: return ([], [], None)
    load = next(p for p in segments if p[0] == 1 and p[3] <= strva < p[3]+p[5])
    base = load[2] + strva - load[3]
    refs = []
    needed = []
    soname = None
    for tag, value in entries:
        if tag in (1, 14):
            start = base + value
            end = data.index(b'\0', start)
            name = data[start:end].decode()
            refs.append((start, end, name))
            if tag == 1: needed.append(name)
            if tag == 14: soname = name
    return needed, refs, soname


def mapped(name):
    return re.sub(r'\.so(?:\.\d+)+$', '.so', name)


if LOCK.exists():
    lock = json.loads(LOCK.read_text())
    packages = lock['packages']
else:
    index = fetch(BASE+'dists/stable/main/binary-aarch64/Packages.gz', CACHE/'Packages.gz')
    packages = {}
    for block in gzip.decompress(index).decode().split('\n\n'):
        fields = {}
        for line in block.splitlines():
            if ': ' in line and not line.startswith(' '):
                k, v = line.split(': ', 1); fields[k] = v
        if fields.get('Package'):
            packages[fields['Package']] = fields
    lock = {'repository': BASE, 'architecture': 'aarch64', 'packages': {}}

files = {}
owners = {}
loaded = set()


def load_package(name):
    if name in loaded: return
    pkg = packages[name]
    data = fetch(BASE+pkg['Filename'], CACHE/(name+'.deb'), pkg['SHA256'])
    with tarfile.open(fileobj=io.BytesIO(ar_data(data)), mode='r:*') as tar:
        for member in tar:
            if member.isfile():
                path = member.name
                if '/bin/' in path or '/lib/' in path or '/libexec/' in path or '/share/qemu/' in path or '/share/licenses/' in path:
                    content = tar.extractfile(member).read()
                    files[path] = content
                    owners[path] = name
    loaded.add(name)
    if not LOCK.exists(): lock['packages'][name] = pkg


for name in ('proot', 'qemu-common'):
    load_package(name)

# Distribution build: compile a server-only QEMU instead of shipping the broad
# Termux desktop/audio dependency graph (which pulled in AGPL Berkeley DB).
minimal = CACHE/'qemu-minimal-install/bin'
if not all((minimal/name).is_file() for name in ('qemu-system-aarch64','qemu-img')):
    subprocess.run(['python3',str(ROOT/'scripts/build_qemu_minimal.py')],check=True)
for name in ('qemu-system-aarch64','qemu-img'):
    path='phoneserver/bin/'+name
    files[path]=(minimal/name).read_bytes()
    owners[path]='qemu-common'

# Resolve ELF NEEDED names from package payloads rather than pulling Python and tools.
todo = [p for p in files if p.endswith(('/bin/proot', '/bin/qemu-system-aarch64', '/bin/qemu-img')) or 'proot/loader' in p]
selected = set()
system = {'libc.so', 'libm.so', 'libdl.so', 'liblog.so', 'libandroid.so', 'libz.so', 'libstdc++.so'}
while todo:
    path = todo.pop()
    if path in selected: continue
    info = elf_info(files[path])
    if info is None: continue
    selected.add(path)
    for dependency in info[0]:
        if dependency in system: continue
        found = next((p for p in files if pathlib.PurePosixPath(p).name == dependency or (elf_info(files[p]) or [None,None,None])[2] == dependency), None)
        if found is None:
            # Debian development symlinks often point at a versioned real file.
            candidate = dependency.split('.so')[0]
            guesses = {'libglib-2.0': 'glib', 'libgobject-2.0': 'glib', 'libgmodule-2.0': 'glib', 'libgio-2.0': 'glib', 'libfdt': 'dtc', 'libasound': 'alsa-lib', 'libjack': 'jack2', 'libpulse': 'pulseaudio', 'libpulsecommon-17.0': 'pulseaudio', 'libbz2': 'libbz2', 'libcurl': 'libcurl', 'libgmp': 'libgmp', 'libgnutls': 'libgnutls', 'libjpeg': 'libjpeg-turbo', 'liblzo2': 'liblzo', 'libhogweed': 'libnettle', 'libnettle': 'libnettle', 'libnfs': 'libnfs', 'libpixman-1': 'libpixman', 'libpng16': 'libpng', 'libslirp': 'libslirp', 'libspice-server': 'libspice-server', 'libusb-1.0': 'libusb', 'libusbredirparser': 'libusbredir', 'libncursesw': 'ncurses', 'libtinfo': 'ncurses', 'libc++_shared': 'libc++', 'libtalloc': 'libtalloc', 'libpcre2-8': 'pcre2', 'libffi': 'libffi', 'libiconv': 'libiconv', 'libintl': 'libintl', 'liblzma': 'liblzma', 'libssl': 'openssl', 'libcrypto': 'openssl', 'libbrotlidec': 'libbrotli', 'libbrotlicommon': 'libbrotli', 'libnghttp2': 'libnghttp2', 'libnghttp3': 'libnghttp3', 'libngtcp2_crypto_ossl': 'libngtcp2', 'libngtcp2': 'libngtcp2', 'libssh2': 'libssh2', 'libcares': 'c-ares', 'libunistring': 'libunistring', 'libidn2': 'libidn2', 'libxml2': 'libxml2', 'libogg': 'libogg', 'libvorbis': 'libvorbis', 'libvorbisenc': 'libvorbis', 'libsndfile': 'libsndfile', 'libFLAC': 'libflac', 'libopus': 'libopus', 'libmp3lame': 'libmp3lame', 'libmpg123': 'mpg123', 'libdbus-1': 'dbus', 'libasyncns': 'libasyncns', 'libwebrtc_audio_processing': 'libwebrtc-audio-processing', 'libwebrtc-audio-coding-1': 'libwebrtc-audio-processing', 'libwebrtc-audio-processing-1': 'libwebrtc-audio-processing', 'libelf': 'libelf', 'libdw': 'libdw', 'libzstd': 'zstd', 'libgcrypt': 'libgcrypt', 'libgpg-error': 'libgpg-error', 'libtasn1': 'libtasn1', 'libp11-kit': 'libp11-kit', 'libandroid-support': 'libandroid-support', 'libandroid-shmem': 'libandroid-shmem'}
            guesses.update({'libz': 'zlib', 'liburing': 'liburing', 'libuuid': 'libuuid', 'libcap': 'libcap', 'libandroid-glob': 'libandroid-glob', 'libandroid-posix-semaphore': 'libandroid-posix-semaphore', 'libandroid-spawn': 'libandroid-spawn', 'libandroid-execinfo': 'libandroid-execinfo', 'libexpat': 'libexpat', 'libsamplerate': 'libsamplerate'})
            guesses['libp11-kit'] = 'p11-kit'
            guesses['libmpg123'] = 'libmpg123'
            guesses['libsasl2'] = 'libsasl'
            guesses.update({'libgstapp-1.0': 'gst-plugins-base', 'libgstbase-1.0': 'gstreamer', 'libgstreamer-1.0': 'gstreamer', 'libgstaudio-1.0': 'gst-plugins-base', 'libgstvideo-1.0': 'gst-plugins-base', 'liborc-0.4': 'liborc', 'liblz4': 'liblz4', 'libspeexdsp': 'speexdsp', 'libltdl': 'libltdl', 'libsoxr': 'libsoxr'})
            if candidate.startswith('libpulsecommon-'): guesses[candidate] = 'pulseaudio'
            package = guesses.get(candidate, candidate)
            if package not in packages:
                simplified = re.sub(r'-[0-9].*$', '', candidate)
                package = next((n for n in (simplified, simplified.removeprefix('lib')) if n in packages), package)
            if package in packages:
                load_package(package)
            else:
                # Package splits and SONAMEs vary; inspect direct declared dependencies.
                declared = packages[owners[path]].get('Depends', '')
                for alternative in declared.split(','):
                    name = alternative.strip().split(' ')[0]
                    if name in packages and name not in ('python', 'perl', 'bash'):
                        load_package(name)
            matches = [p for p in files if pathlib.PurePosixPath(p).name == dependency or pathlib.PurePosixPath(p).name.startswith(dependency+'.') or (elf_info(files[p]) or [None,None,None])[2] == dependency]
            if not matches: raise RuntimeError('라이브러리 없음: '+dependency+' in '+package)
            found = matches[0]
        todo.append(found)

manifest = []
for old in OUT.glob('*.so'):
    old.unlink()
for path in sorted(selected):
    data = clear_build_runpath(bytearray(files[path]))
    for start, end, old in elf_info(data)[1]:
        new = mapped(old).encode()
        data[start:end] = new + b'\0'*(end-start-len(new))
    if path.rsplit('/',1)[-1].startswith('libslirp'):
        old = b'/data/data/com.termux/files/usr/etc/resolv.conf'
        new = b'./etc/resolv.conf'
        if old not in data: raise RuntimeError('libslirp DNS 경로 패치 검토 필요')
        data = data.replace(old,new+b'\0'*(len(old)-len(new)))
    base = pathlib.PurePosixPath(path).name
    if '/bin/' in path or '/libexec/' in path:
        base = 'lib'+base+'.so'
    else: base = mapped(elf_info(files[path])[2] or base)
    (OUT/base).write_bytes(data)
    manifest.append({'file': base, 'package': owners[path], 'sha256': hashlib.sha256(data).hexdigest()})

for existing in FIRMWARE.iterdir():
    if existing.is_dir(): shutil.rmtree(existing)
    else: existing.unlink()
for path, data in files.items():
    if '/share/qemu/' in path and path.rsplit('/',1)[-1] in ('edk2-aarch64-code.fd','edk2-arm-vars.fd','edk2-licenses.txt'):
        relative = path.split('/share/qemu/',1)[1]
        dest = FIRMWARE/relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)

if not LOCK.exists(): LOCK.write_text(json.dumps(lock, indent=2)+'\n')
(ROOT/'app/src/main/assets/runtime-manifest.json').write_text(json.dumps(manifest, indent=2)+'\n')
licenses = ROOT/'app/src/main/assets/licenses'
licenses.mkdir(parents=True,exist_ok=True)
vendored_recipes={path.name.removesuffix('-source.txt'):path.read_bytes() for path in licenses.glob('*-source.txt')}
for old in licenses.glob('*-source.txt'):
    old.unlink()
snapshot_file=ROOT/'third_party/termux-runtime-snapshot.json'
if snapshot_file.exists():
    snapshot=json.loads(snapshot_file.read_text())
    tree={'sha':snapshot['git_tree'],'tree':snapshot['files']}
else:
    tree = json.loads(fetch('https://api.github.com/repos/termux/termux-packages/git/trees/master?recursive=1',CACHE/'source-tree.json'))
recipe_paths = [entry['path'] for entry in tree['tree']]
def source_recipe(name):
    direct = 'packages/'+name+'/build.sh'
    if direct in recipe_paths: return direct
    sub = next((p for p in recipe_paths if p.endswith('/'+name+'.subpackage.sh')),None)
    if sub: return sub.rsplit('/',1)[0]+'/build.sh'
    raise RuntimeError('소스 레시피를 찾을 수 없음: '+name)
from concurrent.futures import ThreadPoolExecutor
def copy_recipe(name):
    if name in vendored_recipes:
        (licenses/(name+'-source.txt')).write_bytes(vendored_recipes[name])
        return
    path=source_recipe(name)
    fetch('https://raw.githubusercontent.com/termux/termux-packages/'+tree['sha']+'/'+path,CACHE/(name+'-source.txt'))
    shutil.copy2(CACHE/(name+'-source.txt'),licenses/(name+'-source.txt'))
with ThreadPoolExecutor(max_workers=6) as pool:
    list(pool.map(copy_recipe,sorted(loaded)))
fetch('https://www.gnu.org/licenses/old-licenses/gpl-2.0.txt',licenses/'GPL-2.0.txt')
(licenses/'NOTICE.txt').write_text('PRoot and QEMU are bundled as separate executable programs.\nTermux package versions and binary checksums: runtime-lock.json.\nUpstream source URLs and license identifiers: adjacent *-source.txt recipes.\nRecipe repository snapshot: '+tree['sha']+'\nPublic redistribution requires satisfying each upstream license and corresponding-source requirements.\n')
print('번들 실행 파일:', len(manifest), '| 패키지:', len(loaded))
