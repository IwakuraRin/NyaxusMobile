"""Verify the packaged debug APK with Android SDK build-tools, without a device."""
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
apk = Path(sys.argv[1]) if len(sys.argv) > 1 else root / 'app/build/outputs/apk/debug/app-debug.apk'


def build_tools():
    sdk = os.getenv('ANDROID_HOME') or os.getenv('ANDROID_SDK_ROOT')
    properties = root / 'local.properties'
    if not sdk and properties.is_file():
        for line in properties.read_text().splitlines():
            if line.startswith('sdk.dir='):
                sdk = line.split('=', 1)[1].strip()
                break
    if not sdk:
        raise SystemExit('Set ANDROID_HOME or sdk.dir in local.properties')
    directory = Path(sdk) / 'build-tools'
    if os.getenv('CONE_BUILD_TOOLS'):
        return directory / os.environ['CONE_BUILD_TOOLS']
    installed = [p for p in directory.glob('*') if re.fullmatch(r'\d+\.\d+\.\d+', p.name)
                 and all((p / name).is_file() for name in ('aapt', 'dexdump'))]
    if not installed:
        raise SystemExit(f'Android SDK build-tools missing in {directory}')
    return max(installed, key=lambda p: tuple(map(int, p.name.split('.'))))


tools = build_tools()


def require(condition, description):
    if not condition:
        raise SystemExit('APK isolation check failed: ' + description)


def tree(name):
    return subprocess.check_output([tools/'aapt', 'dump', 'xmltree', apk, name], text=True)


# ELF e_machine must match the ABI directory used by PackageManager.
with ZipFile(apk) as archive:
    for abi, machine in {'arm64-v8a': 183, 'armeabi-v7a': 40, 'x86_64': 62, 'x86': 3}.items():
        with archive.open(f'lib/{abi}/libconeproxy.so') as proxy:
            header = proxy.read(20)
            require(header.startswith(b'\x7fELF') and int.from_bytes(header[18:20], 'little') == machine, abi)

manifest = tree('AndroidManifest.xml')
for attr in ('allowBackup', 'fullBackupContent', 'usesCleartextTraffic'):
    require(re.search(r'android:' + attr + r'\(0x\w+\)=\(type 0x12\)0x0\s', manifest), attr)
require('android:dataExtractionRules(' in manifest, 'dataExtractionRules')
rules = tree('res/xml/data_extraction_rules.xml')
domains = set('root file database sharedpref external device_root device_file device_database device_sharedpref'.split())
for section in ('cloud-backup', 'device-transfer'):
    found = re.search(r'^  E: ' + section + r' .*?(?=^  E: |\Z)', rules, re.S | re.M)
    require(found, section)
    entries = found.group().split('E: exclude ')[1:]
    require(len(entries) == len(domains), section)
    for domain in domains:
        require(any(f'domain="{domain}"' in e and 'path="."' in e for e in entries), domain)

# In the debug build all four setters take the same constant false register.
setters = {'FileAccess', 'ContentAccess', 'FileAccessFromFileURLs', 'UniversalAccessFromFileURLs'}
seen = set()
zero = None
inside = False
with subprocess.Popen([tools/'dexdump', '-d', apk], stdout=subprocess.PIPE,
                      text=True, errors='replace') as dump:
    for line in dump.stdout:
        if '|[' in line:
            inside = 'com.conecode.cloud.MainActivity.configureWebView:' in line
            zero = None
        if not inside or '|' not in line:
            continue
        constant = re.search(r'const/4 (v\d+), #int 0 ', line)
        if constant:
            zero = constant[1]
            continue
        setter = re.search(r'invoke-virtual \{v\d+, (v\d+)\}, Landroid/webkit/WebSettings;.setAllow(\w+):', line)
        if setter and setter[2] in setters:
            require(zero == setter[1], setter[2])
            seen.add(setter[2])
        else:
            zero = None
    require(dump.wait() == 0, 'dexdump')
require(seen == setters, 'WebView settings')
print('APK verified: four native proxy ABIs present; backups, device transfer, cleartext and four WebView local-access flags disabled')
