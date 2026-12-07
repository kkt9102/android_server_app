#!/usr/bin/env python3
"""Build the server-only ARM64 QEMU engine using Android NDK on macOS/Linux.

No audio, JACK/Berkeley DB, SPICE, GStreamer, remote block drivers or TLS backends.
The independently licensed PRoot executable is prepared by prepare_runtime.py.
"""
import hashlib
import io
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tarfile
import fcntl
from concurrent.futures import ThreadPoolExecutor

ROOT=pathlib.Path(__file__).resolve().parents[1]
CACHE=ROOT/'runtime-cache'
CACHE.mkdir(exist_ok=True)
build_lock=(CACHE/'qemu-minimal.lock').open('w')
fcntl.flock(build_lock,fcntl.LOCK_EX)
SOURCE=CACHE/'qemu-minimal-src'
BUILD=CACHE/'qemu-minimal-build'
PREFIX=CACHE/'qemu-sysroot/usr'
VENDOR=ROOT/'third_party/qemu-android'
LOCK=json.loads((ROOT/'runtime-lock.json').read_text())
if (CACHE/'source-tree.json').exists():
    TREE=json.loads((CACHE/'source-tree.json').read_text())
else:
    snapshot=json.loads((VENDOR/'snapshot.json').read_text())
    TREE={'sha':snapshot['git_tree'],'tree':snapshot['files']}
SNAPSHOT=TREE['sha']
BUILDER='packages/qemu-system-x86-64-headless/'

def fetch(url,path,sha256=None,git_sha=None):
    path.parent.mkdir(parents=True,exist_ok=True)
    if not path.exists():
        temp=path.with_suffix(path.suffix+'.part')
        subprocess.run(['curl','-fsSL','--retry','3','--max-time','300',url,'-o',str(temp)],check=True)
        temp.replace(path)
    data=path.read_bytes()
    if sha256 and hashlib.sha256(data).hexdigest()!=sha256: raise RuntimeError('SHA-256 mismatch: '+path.name)
    if git_sha and hashlib.sha1(b'blob '+str(len(data)).encode()+b'\0'+data).hexdigest()!=git_sha: raise RuntimeError('Git blob mismatch: '+path.name)
    return data

def ar_data(data):
    assert data[:8]==b'!<arch>\n'
    off=8
    while off+60<=len(data):
        name=data[off:off+16].decode().strip().rstrip('/')
        size=int(data[off+48:off+58])
        if name.startswith('data.tar'): return data[off+60:off+60+size]
        off+=60+size+size%2
    raise RuntimeError('Invalid deb')

qemu_tar=CACHE/'qemu-11.1.4.tar.xz'
fetch('https://download.qemu.org/qemu-11.1.4.tar.xz',qemu_tar,'2ec793f6eb71425797906837e05f7539df2ba580810d5bcfcbb06f2dc9b07458')

entries=[e for e in TREE['tree'] if e['path'].startswith(BUILDER) and (e['path'].endswith(('.patch','.S','.h')) or e['path']==BUILDER+'build.sh')]
def vendor(entry):
    relative=entry['path'].removeprefix(BUILDER)
    fetch('https://raw.githubusercontent.com/termux/termux-packages/'+SNAPSHOT+'/'+entry['path'],VENDOR/relative,git_sha=entry['sha'])
with ThreadPoolExecutor(max_workers=6) as pool: list(pool.map(vendor,entries))
(VENDOR/'snapshot.json').write_text(json.dumps({'repository':'https://github.com/termux/termux-packages','git_tree':SNAPSHOT,'files':entries},indent=2)+'\n')

packages=['glib','libslirp','dtc','libiconv','pcre2','libandroid-support','zlib','libandroid-shmem']
PREFIX.mkdir(parents=True,exist_ok=True)
for name in packages:
    package=LOCK['packages'][name]
    data=fetch(LOCK['repository']+package['Filename'],CACHE/(name+'.deb'),package['SHA256'])
    with tarfile.open(fileobj=io.BytesIO(ar_data(data))) as tar:
        for member in tar:
            marker='/files/usr/'
            if marker not in member.name: continue
            relative=member.name.split(marker,1)[1]
            if not relative.startswith(('include/','lib/')): continue
            dest=PREFIX/relative
            if member.isdir(): dest.mkdir(parents=True,exist_ok=True)
            elif member.isfile():
                dest.parent.mkdir(parents=True,exist_ok=True)
                content=tar.extractfile(member).read()
                if not dest.is_file() or dest.read_bytes()!=content: dest.write_bytes(content)
            elif member.issym() and not dest.exists():
                dest.parent.mkdir(parents=True,exist_ok=True)
                dest.symlink_to(member.linkname)
for pc in PREFIX.rglob('*.pc'):
    text=pc.read_text().replace('/data/data/com.termux/files/usr',str(PREFIX))
    if pc.read_text()!=text: pc.write_text(text)

if not SOURCE.exists():
    SOURCE.mkdir()
    subprocess.run(['tar','-xf',str(qemu_tar),'--strip-components=1','-C',str(SOURCE)],check=True)
    for patch in sorted(VENDOR.glob('[0-9]*.patch')):
        content=patch.read_text().replace('@TERMUX_PREFIX@','/usr')
        subprocess.run(['patch','-p1','--batch'],input=content,text=True,cwd=SOURCE,check=True)

local_patch_marker=SOURCE/'.phoneserver-patches'
if not local_patch_marker.exists():
    for patch in sorted(VENDOR.glob('phoneserver-*.patch')):
        subprocess.run(['patch','-p1','--batch'],input=patch.read_text(),text=True,cwd=SOURCE,check=True)
    local_patch_marker.touch()

ndk=os.environ.get('ANDROID_NDK_HOME')
if not ndk:
    sdk=pathlib.Path(os.environ.get('ANDROID_HOME',str(pathlib.Path.home()/'Library/Android/sdk')))
    ndk=str(sdk/'ndk/27.1.12297006')
toolchain=pathlib.Path(ndk)/'toolchains/llvm/prebuilt'/('darwin-x86_64' if sys.platform=='darwin' else 'linux-x86_64')/'bin'
cc=toolchain/'aarch64-linux-android29-clang'
cxx=toolchain/'aarch64-linux-android29-clang++'
assert cc.exists(), 'ANDROID_NDK_HOME must point at Android NDK r27 or newer'
BUILD.mkdir(exist_ok=True)
env=os.environ.copy()
if not (CACHE/'build-tools/bin/meson').exists() or not (CACHE/'build-tools/bin/ninja').exists():
    subprocess.run([sys.executable,'-m','venv',str(CACHE/'build-tools')],check=True)
    subprocess.run([str(CACHE/'build-tools/bin/pip'),'install','-r',str(ROOT/'scripts/qemu-build-requirements.txt')],check=True)
env['PATH']=str(CACHE/'build-tools/bin')+os.pathsep+str(toolchain)+os.pathsep+env['PATH']
env['PKG_CONFIG_LIBDIR']=str(PREFIX/'lib/pkgconfig')
env['PKG_CONFIG_PATH']=''
env['PKG_CONFIG']=shutil.which('pkg-config')
for key,tool in {'AR':'llvm-ar','RANLIB':'llvm-ranlib','NM':'llvm-nm','STRIP':'llvm-strip','OBJCOPY':'llvm-objcopy','READELF':'llvm-readelf'}.items():
    env[key]=str(toolchain/tool)
env['CFLAGS']='-O2 -fPIC -D__BIONIC__=1 -I'+str(PREFIX/'include')+' -ffile-prefix-map='+str(ROOT)+'=/source/phoneserver -fdebug-prefix-map='+str(ROOT)+'=/source/phoneserver'
env['CXXFLAGS']=env['CFLAGS']
env['LDFLAGS']='-L'+str(PREFIX/'lib')+' -Wl,-rpath-link,'+str(PREFIX/'lib')+' -Wl,-z,max-page-size=16384 -landroid-shmem -llog'
setjmp=BUILD/'setjmp'
setjmp.mkdir(exist_ok=True); (setjmp/'private').mkdir(exist_ok=True)
for path in (VENDOR/'setjmp-aarch64').iterdir():
    dest=setjmp/(path.name.replace('private-','private/'))
    shutil.copy2(path,dest)
subprocess.run([str(cc),'-I.', '-c','setjmp.S','-o','setjmp.o'],cwd=setjmp,check=True)
subprocess.run([str(toolchain/'llvm-ar'),'rcs',str(BUILD/'libandroid-setjmp.a'),str(setjmp/'setjmp.o')],check=True)
env['LDFLAGS']+=' -L'+str(BUILD)+' -l:libandroid-setjmp.a'

if not (BUILD/'build.ninja').exists():
    command=[str(SOURCE/'configure'),'--prefix=/usr','--target-list=aarch64-softmmu',
        '--cross-prefix='+str(toolchain/'aarch64-linux-android-'),'--cpu=aarch64','--cc='+str(cc),'--cxx='+str(cxx),'--host-cc=/usr/bin/cc',
        '--without-default-features','--enable-system','--disable-user','--enable-tools',
        '--enable-tcg','--enable-slirp','--enable-fdt=system','--disable-docs','--disable-guest-agent',
        '--disable-modules','--disable-vfio-user-server','--audio-drv-list=',
        '--disable-stack-protector','--enable-coroutine-pool','--enable-trace-backends=nop',
        '--extra-cflags='+env['CFLAGS'],'--extra-cxxflags='+env['CXXFLAGS'],'--extra-ldflags='+env['LDFLAGS']]
    subprocess.run(command,cwd=BUILD,env=env,check=True)
subprocess.run(['ninja','-j4','qemu-system-aarch64','qemu-img'],cwd=BUILD,env=env,check=True)
install=CACHE/'qemu-minimal-install/bin'
install.mkdir(parents=True,exist_ok=True)
for name in ('qemu-system-aarch64','qemu-img'):
    subprocess.run([str(toolchain/'llvm-strip'),'--strip-unneeded','-o',str(install/name),str(BUILD/name)],check=True)
print('Minimal QEMU built:',install)
