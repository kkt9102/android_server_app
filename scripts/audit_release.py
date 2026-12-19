#!/usr/bin/env python3
"""Check the public source selection and final APK before uploading a release."""
import argparse
import json
import pathlib
import re
import struct
import subprocess
import zipfile

ROOT=pathlib.Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--apk',type=pathlib.Path)
parser.add_argument('--build-tools',type=pathlib.Path,help='Android SDK build-tools directory with apksigner and aapt')
parser.add_argument('--continuity',action='store_true',help='Check the separate PhoneServer 24 package')
parser.add_argument('--staged',action='store_true')
args=parser.parse_args()
secret_patterns=[rb'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----',rb'gh[pousr]_[A-Za-z0-9]{36,}',rb'github_pat_[A-Za-z0-9_]{50,}',rb'AKIA[0-9A-Z]{16}']
errors=[]

def inspect_content(name,data):
    local_login=re.escape(pathlib.Path.home().name.encode())
    if re.search(rb'/Users/[A-Za-z0-9_.-]+/',data) or re.search(rb'/home/'+local_login+rb'/',data):
        errors.append(name+': local user path')
    for pattern in secret_patterns:
        if re.search(pattern,data): errors.append(name+': credential marker')

def sensitive_path(name):
    parts=pathlib.PurePosixPath(name).parts
    return any(p in ('.codex','.agents','.gradle','.kotlin','.idea','runtime-cache','release-private','build','dist') for p in parts) or any(
        p.startswith('.env') or p.lower() in ('agents.md','claude.md','gemini.md','develop.md','local.properties') or 'prompt' in p.lower() or '프롬프트' in p for p in parts
    ) or name.endswith(('.jks','.keystore','.pem','.key','.p12','.pfx','.hprof','.log','.qcow2','.img','.iso'))

if args.staged:
    names=subprocess.check_output(['git','diff','--cached','--name-only','-z'],cwd=ROOT).decode().split('\0')
    names=[n for n in names if n]
    assert names,'No staged files to audit'
    for name in names:
        if sensitive_path(name): errors.append(name+': excluded private/generated file')
        else: inspect_content(name,subprocess.check_output(['git','show',':'+name],cwd=ROOT))
    print('Staged files reviewed:',len(names))

if args.apk:
    def sdk_command(tool, *options):
        binary = str(args.build_tools / tool) if args.build_tools else tool
        return subprocess.check_output([binary, *options, str(args.apk)], text=True)
    certs = sdk_command('apksigner','verify','--print-certs')
    digests = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]+)$',certs,re.M)
    expected_signer = (ROOT/'gradle/github-signing.sha256').read_text().strip()
    if [digest.lower() for digest in digests] != [expected_signer]:
        errors.append('APK signer differs from v0.1.3')
    metadata = sdk_command('aapt','dump','badging')
    app_id = 'dev.phoneserver.app' + ('.continuity' if args.continuity else '')
    if not metadata.startswith(f"package: name='{app_id}' ") or 'application-debuggable' in metadata:
        errors.append('Wrong package or debuggable APK')
    manifest=json.loads((ROOT/'app/src/main/assets/runtime-manifest.json').read_text())
    expected={'lib/arm64-v8a/'+row['file'] for row in manifest} | {'lib/arm64-v8a/libphoneserver.so'}
    with zipfile.ZipFile(args.apk) as archive:
        actual={name for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')}
        if expected!=actual: errors.append('APK native contents differ from manifest')
        for name in archive.namelist():
            data=archive.read(name)
            inspect_content(name,data)
            if any(term in name for term in ('libdb-','libjack.','libspice-','libpulse.','libgstreamer-')): errors.append(name+': excluded desktop/AGPL dependency')
            if name in actual:
                phoff=struct.unpack_from('<Q',data,32)[0]
                size,count=struct.unpack_from('<HH',data,54)
                for i in range(count):
                    segment=struct.unpack_from('<IIQQQQQQ',data,phoff+i*size)
                    if segment[0]==1 and segment[7]<16384: errors.append(name+': ELF not 16KB aligned')
        for file in (ROOT/'app/src/main/assets/licenses').rglob('*'):
            if file.is_file():
                name='assets/licenses/'+file.relative_to(ROOT/'app/src/main/assets/licenses').as_posix()
                if name not in archive.namelist() or archive.read(name)!=file.read_bytes(): errors.append(name+': stale or missing notice')
        print('APK native files reviewed:',len(actual),'| size MB:',round(args.apk.stat().st_size/1048576,1))

readme=(ROOT/'README.md').read_text()
if re.search(r'^#+\s*(변경|패치|업데이트 내역|Changelog)',readme,re.M|re.I): errors.append('README contains release history')
if errors:
    print('\n'.join(sorted(set(errors))))
    raise SystemExit(1)
print('Release content audit passed')
