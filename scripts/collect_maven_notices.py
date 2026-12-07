#!/usr/bin/env python3
"""Collect the actual APK dependency coordinates and supplied copyright notices."""
import io
import json
import pathlib
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile

ROOT=pathlib.Path(__file__).resolve().parents[1]
ASSETS=ROOT/'app/src/main/assets/licenses'
OUT=ASSETS/'maven-texts'
OUT.mkdir(exist_ok=True)
CACHE=pathlib.Path.home()/'.gradle/caches/modules-2/files-2.1'
artifacts=json.loads((ROOT/'runtime-cache/maven-artifacts.json').read_text())
records=[]
for artifact in artifacts:
    group,name,version=artifact['group'],artifact['name'],artifact['version']
    directory=CACHE/group/name/version
    poms=list(directory.glob('**/*.pom'))
    license_rows=[]; homepage=''
    for pom in poms:
        doc=ET.parse(pom).getroot()
        ns={'m':'http://maven.apache.org/POM/4.0.0'}
        homepage=doc.findtext('m:url',default='',namespaces=ns)
        license_rows=[{'name':n.findtext('m:name',default='',namespaces=ns),'url':n.findtext('m:url',default='',namespaces=ns)} for n in doc.findall('m:licenses/m:license',ns)]
        if license_rows: break
    if not license_rows:
        assert group.startswith(('androidx.','org.jetbrains','org.apache.commons')) or group in ('commons-codec','commons-io','com.google.guava'), 'Unreviewed license: '+group+':'+name
        license_rows=[{'name':'Apache License 2.0','url':'https://www.apache.org/licenses/LICENSE-2.0'}]
    files=list(directory.glob('**/'+artifact['artifact']))
    assert files,artifact['artifact']
    notices=[]
    def copy_notices(archive,prefix=''):
        for path in archive.namelist():
            basename=path.rsplit('/',1)[-1]
            if re.match(r'^(LICENSE|LICENCE|NOTICE|COPYING)([._-].*)?$',basename,re.I) and not path.endswith('/'):
                key=(group+'-'+name+'-'+version+'--'+prefix+path).replace('/','--')
                target=OUT/key
                target.write_bytes(archive.read(path))
                notices.append(target.relative_to(ASSETS).as_posix())
    with zipfile.ZipFile(files[0]) as archive:
        copy_notices(archive)
        if 'classes.jar' in archive.namelist():
            with zipfile.ZipFile(io.BytesIO(archive.read('classes.jar'))) as nested: copy_notices(nested,'classes--')
    records.append({**artifact,'licenses':license_rows,'homepage':homepage,'noticeFiles':notices})

(ASSETS/'maven-components.json').write_text(json.dumps(records,indent=2)+'\n')
apache=ASSETS/'Apache-2.0.txt'
if not apache.exists(): subprocess.run(['curl','-fsSL','--retry','3','https://www.apache.org/licenses/LICENSE-2.0.txt','-o',str(apache)],check=True)
notice=['# Maven runtime dependency notices','',
    'Only releaseRuntimeClasspath artifacts are listed. Test-only dependencies are excluded.','',
    '| Component | Version | License |','|---|---|---|']
for item in records:
    notice.append('| '+item['group']+':'+item['name']+' | '+item['version']+' | '+', '.join(l['name'] for l in item['licenses'])+' |')
(ROOT/'third_party/maven-notices.md').write_text('\n'.join(notice)+'\n')
print('Maven runtime components:',len(records),'| supplied notice files:',sum(len(r['noticeFiles']) for r in records))
