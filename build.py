import os
import subprocess
import sys
import shutil
import glob

# Constants
SDK = os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk')
BT_VER = '35.0.0'
BT = os.path.join(SDK, 'build-tools', BT_VER)
COMPILE_SDK = '36'
JAR = os.path.join(SDK, 'platforms', f'android-{COMPILE_SDK}', 'android.jar')

JAVA_HOME = r'C:\Program Files\Java\jdk-21'
JAR_BIN = os.path.join(JAVA_HOME, 'bin', 'jar.exe')
JAVA_BIN = os.path.join(JAVA_HOME, 'bin', 'java.exe')
JAVAC_BIN = os.path.join(JAVA_HOME, 'bin', 'javac.exe')
KEYTOOL_BIN = os.path.join(JAVA_HOME, 'bin', 'keytool.exe')

FLAVORS = {
    'play': {'app_id': 'com.mag.anyauto2', 'apk': 'anyauto.apk', 'aab': 'anyauto.aab', 'version_code': '27', 'version_name': '0.27'},
    'test': {'app_id': 'com.mag.anyauto2.test', 'apk': 'anyauto-test.apk', 'aab': 'anyauto-test.aab', 'version_code': '27', 'version_name': '0.27'},
    # This APK is for OEM system-image integration only. It never falls back to the local key.
    'oem': {'app_id': 'com.mag.anyauto2.oem', 'apk': 'anyauto-oem.apk', 'aab': None},
}
requested_flavor = os.environ.get('ANYAUTO_FLAVOR')
legacy_app_id = os.environ.get('ANYAUTO_APP_ID')
if requested_flavor is None and legacy_app_id is not None:
    requested_flavor = next((name for name, data in FLAVORS.items()
                             if data['app_id'] == legacy_app_id), None)
if requested_flavor is None:
    requested_flavor = 'play'
if requested_flavor not in FLAVORS:
    raise ValueError('Unsupported AnyAuto flavor')
FLAVOR = requested_flavor
CONFIG = FLAVORS[FLAVOR]
APP_ID = CONFIG['app_id']
if legacy_app_id is not None and legacy_app_id != APP_ID:
    raise ValueError('ANYAUTO_APP_ID does not match ANYAUTO_FLAVOR')
IS_OEM = FLAVOR == 'oem'
TARGET_SDK = '36'
VERSION_CODE = CONFIG.get('version_code', '24')
VERSION_NAME = CONFIG.get('version_name', '0.24')
APK = CONFIG['apk']
AAB = CONFIG['aab']
BUNDLETOOL = os.path.abspath('tools/bundletool.jar')

def download_bundletool():
    if os.path.exists(BUNDLETOOL):
        return
    print("Downloading bundletool...")
    os.makedirs('tools', exist_ok=True)
    url = "https://github.com/google/bundletool/releases/download/1.17.2/bundletool-all-1.17.2.jar"
    import urllib.request
    try:
        urllib.request.urlretrieve(url, BUNDLETOOL)
    except Exception as e:
        print(f"Failed to download bundletool: {e}")
        sys.exit(1)

def run(cmd, shell=False, cwd=None):
    print(f"Running: {cmd}")
    subprocess.check_call(cmd, shell=shell, cwd=cwd)

def get_env_vars(filepath):
    vars = {}
    if not os.path.exists(filepath):
        return vars
    with open(filepath, 'r') as f:
        for line in f:
            line = line.strip()
            if line.startswith('LIB_'):
                key, value = line.split('=', 1)
                vars[key] = value.strip().strip('"')
    return vars

def main():
    # Match build.sh: refresh the dependency closure when the roots change.
    run([sys.executable, '-I', 'tools/fetch-deps.py', '--roots', 'tools/deps.txt', '--out', 'libs', '--ensure'])
    run([sys.executable, '-I', 'tools/fetch-deps.py', '--roots', 'tools/merger-deps.txt', '--out', 'tools/merger', '--env', 'jvm', '--ensure'])
    if not os.path.exists('build'):
        os.makedirs('build')

    # Clean build except libres
    for item in os.listdir('build'):
        if item != 'libres':
            path = os.path.join('build', item)
            if os.path.isdir(path):
                shutil.rmtree(path)
            else:
                os.remove(path)

    if os.path.exists(APK):
        os.remove(APK)
    if AAB and os.path.exists(AAB):
        os.remove(AAB)

    os.makedirs('build/gen', exist_ok=True)
    os.makedirs('build/classes', exist_ok=True)
    os.makedirs('build/dex', exist_ok=True)
    os.makedirs('build/libres', exist_ok=True)
    os.makedirs('build/javares', exist_ok=True)

    # 1. Load dependencies
    app_deps = get_env_vars('libs/deps.env')
    merger_deps = get_env_vars('tools/merger/deps.env')

    merger_cp = merger_deps.get('LIB_JARS', '').replace(' ', os.pathsep).replace('/', os.sep)
    lib_cp = app_deps.get('LIB_JARS', '').replace(' ', os.pathsep).replace('/', os.sep)
    lib_manifests = app_deps.get('LIB_MANIFESTS', '').replace(' ', os.pathsep).replace('/', os.sep)

    min_sdk = int(app_deps.get('LIB_MIN_SDK', 29))
    if min_sdk < 29:
        min_sdk = 29

    # 2. Manifest merger
    run([
        JAVA_BIN, '-cp', merger_cp, 'com.android.manifmerger.Merger',
        '--main', 'AndroidManifest.xml',
        '--libs', lib_manifests,
        '--property', f'PACKAGE={APP_ID}',
        '--property', f'MIN_SDK_VERSION={min_sdk}',
        '--property', f'TARGET_SDK_VERSION={TARGET_SDK}',
        '--property', f'VERSION_CODE={VERSION_CODE}',
        '--property', f'VERSION_NAME={VERSION_NAME}',
        '--remove-tools-declarations', '--log', 'WARNING',
        '--out', 'build/AndroidManifest.xml'
    ])

    # 3. Resources
    run([sys.executable, '-I', 'tools/test-label.py', 'build/AndroidManifest.xml', APP_ID])
    aapt2 = os.path.join(BT, 'aapt2.exe')
    link_res = []
    lib_res_dirs = app_deps.get('LIB_RES_DIRS', '').split(' ')
    for d in lib_res_dirs:
        if not d: continue
        d = d.replace('/', os.sep)
        flat = os.path.join('build', 'libres', os.path.basename(os.path.dirname(d)) + '.zip')
        if not os.path.exists(flat):
            run([aapt2, 'compile', '--dir', d, '-o', flat])
        link_res.extend(['-R', flat])

    run([aapt2, 'compile', '--dir', 'res', '-o', 'build/res.zip'])

    link_cmd = [
        aapt2, 'link', '-o', 'build/base.apk', '-I', JAR,
        '--manifest', 'build/AndroidManifest.xml',
        '--java', 'build/gen', '--custom-package', 'com.mag.anyauto2',
        '--auto-add-overlay'
    ]
    # Try multiple --extra-packages for Windows compatibility
    for pkg in app_deps.get('LIB_R_PACKAGES', '').split(':'):
        if pkg:
            link_cmd.extend(['--extra-packages', pkg])

    link_cmd.extend(link_res)
    link_cmd.extend(['-R', 'build/res.zip'])
    if app_deps.get('LIB_ASSETS'):
        for a in app_deps['LIB_ASSETS'].split(' '):
            link_cmd.extend(['-A', a.replace('/', os.sep)])

    run(link_cmd)

    # 4. AIDL & Compile
    aidl = os.path.join(BT, 'aidl.exe')
    framework_aidl = os.path.join(SDK, 'platforms', f'android-{COMPILE_SDK}', 'framework.aidl')
    src_dir = os.path.abspath('src')
    gen_dir = os.path.abspath('build/gen')
    aidl_file = os.path.abspath('src/com/mag/anyauto2/IDisplayService.aidl')

    run([
        aidl, f'-p{framework_aidl}', f'-I{src_dir}', f'-o{gen_dir}',
        aidl_file
    ])

    java_files = []
    for root, dirs, files in os.walk('src'):
        for file in files:
            if file.endswith('.java'):
                java_files.append(os.path.abspath(os.path.join(root, file)))
    for root, dirs, files in os.walk('build/gen'):
        for file in files:
            if file.endswith('.java'):
                java_files.append(os.path.abspath(os.path.join(root, file)))

    run([
        JAVAC_BIN, '--release', '17', '-nowarn', '-Xlint:-deprecation', '-Xlint:-options', '-encoding', 'UTF-8',
        '-classpath', f'{JAR}{os.pathsep}{lib_cp}', '-d', 'build/classes'
    ] + java_files)

    # 5. Dex
    # Jar the classes first to avoid directory issues with d8 on Windows
    run([JAR_BIN, 'cf', 'build/classes.jar', '-C', 'build/classes', '.'])

    d8 = os.path.join(BT, 'd8.bat')
    lib_jars = [j.replace('/', os.sep) for j in app_deps.get('LIB_JARS', '').split(' ')]
    run([d8, '--release', '--min-api', str(min_sdk), '--lib', JAR, '--output', 'build/dex', 'build/classes.jar'] + lib_jars, shell=True)

    # 6. Package, align, sign
    run(['py', 'tools/javares.py', 'build/javares'] + lib_jars)

    shutil.copy('build/base.apk', 'build/unsigned.apk')

    native_dirs = app_deps.get('LIB_NATIVE_DIRS', '').split()
    run(['py', '-I', 'tools/native-libs.py', 'build/native'] + native_dirs)
    if os.path.isdir('build/native/lib'):
        run([JAR_BIN, 'uf', os.path.abspath('build/unsigned.apk'), 'lib'], cwd='build/native')

    # Use jar to update the APK
    dex_files = glob.glob('build/dex/classes*.dex')
    for f in dex_files:
        run([JAR_BIN, 'uf', os.path.abspath('build/unsigned.apk'), os.path.basename(f)], cwd='build/dex', shell=True)

    if os.path.exists('build/javares') and os.listdir('build/javares'):
        run([JAR_BIN, 'uf', os.path.abspath('build/unsigned.apk'), '.'], cwd='build/javares', shell=True)

    zipalign = os.path.join(BT, 'zipalign.exe')
    run([zipalign, '-f', '4', 'build/unsigned.apk', 'build/aligned.apk'])

    apksigner = os.path.join(BT, 'apksigner.bat')
    if IS_OEM:
        required = ('ANYAUTO_OEM_KEYSTORE', 'ANYAUTO_OEM_KEY_ALIAS',
                    'ANYAUTO_OEM_STORE_PASS', 'ANYAUTO_OEM_KEY_PASS')
        missing = [name for name in required if not os.environ.get(name)]
        if missing:
            raise RuntimeError('OEM signing requires ' + ', '.join(missing))
        keystore = os.path.normcase(os.path.realpath(os.path.abspath(os.environ['ANYAUTO_OEM_KEYSTORE'])))
        if not os.path.isfile(keystore):
            raise RuntimeError('OEM keystore does not exist')
        local_keystore = os.path.normcase(os.path.realpath(os.path.abspath('keys/anyauto.keystore')))
        if keystore == local_keystore:
            raise RuntimeError('OEM signing must not use keys/anyauto.keystore')
        key_alias = os.environ['ANYAUTO_OEM_KEY_ALIAS']
        run([
            apksigner, 'sign', '--ks', keystore,
            '--ks-pass', 'env:ANYAUTO_OEM_STORE_PASS', '--key-pass', 'env:ANYAUTO_OEM_KEY_PASS',
            '--ks-key-alias', key_alias, '--out', APK, 'build/aligned.apk'
        ], shell=True)
    else:
        keystore = 'keys/anyauto.keystore'
        key_alias = 'anyauto'
        if not os.path.exists(keystore):
            os.makedirs('keys', exist_ok=True)
            run([
                KEYTOOL_BIN, '-genkeypair', '-keystore', keystore,
                '-storepass', 'android', '-keypass', 'android', '-alias', key_alias, '-keyalg', 'RSA', '-keysize', '2048',
                '-validity', '10000', '-dname', 'CN=AnyAuto'
            ])
        run([
            apksigner, 'sign', '--ks', keystore,
            '--ks-pass', 'pass:android', '--ks-key-alias', key_alias, '--out', APK, 'build/aligned.apk'
        ], shell=True)

    # 7. Sanity checks
    print("Running sanity checks...")
    manifest_txt = 'build/manifest.txt'
    # Use aapt2 dump xmltree
    proc = subprocess.run([aapt2, 'dump', 'xmltree', '--file', 'AndroidManifest.xml', APK], capture_output=True, check=True)
    manifest_content = proc.stdout.decode('utf-8', errors='ignore')
    with open(manifest_txt, 'w', encoding='utf-8') as f:
        f.write(manifest_content)

    must = [
        "androidx.car.app.CarAppService", "androidx.car.app.category.NAVIGATION",
        "androidx.car.app.NAVIGATION_TEMPLATES", "androidx.car.app.ACCESS_SURFACE", "androidx.car.app.minCarApiLevel",
        "com.google.android.gms.car.application", "com.mag.anyauto2.PreviewActivity"
    ]
    must_not = ["androidx.car.app.action.NAVIGATE", "androidx.car.app.category.FEATURE_CLUSTER"]

    for m in must:
        if m not in manifest_content:
            print(f"Error: missing from the merged manifest: {m}", file=sys.stderr)
            sys.exit(1)
    for m in must_not:
        if m in manifest_content:
            print(f"Error: must not be in the merged manifest: {m}", file=sys.stderr)
            sys.exit(1)

    dex_classes_txt = 'build/dex-classes.txt'
    dexdump = os.path.join(BT, 'dexdump.exe')
    with open(dex_classes_txt, 'w', encoding='utf-8') as out_f:
        for f in glob.glob('build/dex/classes*.dex'):
            proc = subprocess.run([dexdump, f], capture_output=True, check=True)
            stdout = proc.stdout.decode('utf-8', errors='ignore')
            for line in stdout.splitlines():
                if 'Class descriptor' in line:
                    # Extract L...;
                    parts = line.split(':')
                    if len(parts) > 1:
                        cls = parts[1].strip().strip("'")
                        out_f.write(cls + '\n')

    with open(dex_classes_txt, 'r', encoding='utf-8') as f:
        dex_classes = set(line.strip() for line in f)

    must_classes = [
        "Landroidx/car/app/CarAppService;", "Landroidx/car/app/navigation/model/NavigationTemplate;",
        "Lcom/mag/anyauto2/R;",
        "Lcom/mag/anyauto2/DisplayService;", "Lcom/mag/anyauto2/IDisplayService$Stub;",
        "Lcom/mag/anyauto2/car/AnyAutoService;", "Lcom/mag/anyauto2/Touch;", "Lkotlin/Unit;"
    ]
    for c in must_classes:
        if c not in dex_classes:
            print(f"Error: missing from dex: {c}", file=sys.stderr)
            sys.exit(1)

    # Check for car-app-api.level
    proc = subprocess.run([JAR_BIN, 'tf', APK], capture_output=True, text=True, check=True)
    if 'car-app-api.level' not in proc.stdout:
        print("Error: car-app-api.level is missing from the APK", file=sys.stderr)
        sys.exit(1)

    if IS_OEM:
        print(f"Built OEM APK: {os.path.abspath(APK)} ({os.path.getsize(APK) // 1024} KB)")
        print("Integrate this APK and the same-partition privapp allowlist through the OEM image/OTA build.")
        return

    # --- Build AAB ---
    print("Building AAB...")
    download_bundletool()
    bundle_dir = os.path.abspath('build/bundle/base')
    if os.path.exists('build/bundle'): shutil.rmtree('build/bundle')
    os.makedirs(f"{bundle_dir}/manifest", exist_ok=True)
    os.makedirs(f"{bundle_dir}/dex", exist_ok=True)
    os.makedirs(f"{bundle_dir}/res", exist_ok=True)
    os.makedirs(f"{bundle_dir}/root", exist_ok=True)

    # Link resources in proto format for AAB
    proto_apk = 'build/base-proto.apk'
    aapt2_link_proto = link_cmd[:]
    try:
        idx = aapt2_link_proto.index('-o')
        aapt2_link_proto[idx+1] = proto_apk
    except ValueError:
        pass

    if '--proto-format' not in aapt2_link_proto:
        aapt2_link_proto.append('--proto-format')
    run(aapt2_link_proto)

    # Unzip proto APK to bundle structure
    run([JAR_BIN, 'xf', os.path.abspath(proto_apk)], cwd=bundle_dir, shell=True)
    if os.path.exists(f"{bundle_dir}/AndroidManifest.xml"):
        os.rename(f"{bundle_dir}/AndroidManifest.xml", f"{bundle_dir}/manifest/AndroidManifest.xml")

    # Clean up files not allowed in bundle module root
    for item in os.listdir(bundle_dir):
        if item not in ['manifest', 'dex', 'res', 'root', 'assets', 'lib', 'resources.pb']:
            path = os.path.join(bundle_dir, item)
            if os.path.isdir(path):
                shutil.rmtree(path)
            else:
                os.remove(path)

    # Copy dex
    if os.path.isdir('build/native/lib'):
        shutil.copytree('build/native/lib', os.path.join(bundle_dir, 'lib'), dirs_exist_ok=True)
    for f in dex_files:
        shutil.copy(f, os.path.join(bundle_dir, 'dex', os.path.basename(f)))

    # javares -> root
    if os.path.exists('build/javares') and os.listdir('build/javares'):
        run(['xcopy', '/E', '/I', '/Y', 'build\\javares', f'{bundle_dir}\\root'], shell=True)

    # Bundletool requires a zip of the module
    # Use jar M to avoid creating MANIFEST.MF
    run([JAR_BIN, 'cMf', '../base.zip', '.'], cwd=bundle_dir, shell=True)

    # Build bundle
    run([
        JAVA_BIN, '-jar', BUNDLETOOL, 'build-bundle',
        '--modules=build/bundle/base.zip',
        '--output=' + AAB
    ])

    # Sign AAB
    JARSIGNER_BIN = os.path.join(JAVA_HOME, 'bin', 'jarsigner.exe')
    run([
        JARSIGNER_BIN, '-keystore', keystore,
        '-storepass', 'android', '-keypass', 'android',
        AAB, key_alias
    ])

    print(f"Built APK: {os.path.abspath(APK)} ({os.path.getsize(APK) // 1024} KB)")
    print(f"Built AAB: {os.path.abspath(AAB)} ({os.path.getsize(AAB) // 1024} KB)")

if __name__ == '__main__':
    main()
