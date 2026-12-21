# Compile-only check of the Ratcomms firmware with the real ESP32-S3 toolchain and Arduino core 2.0.17
# (what PlatformIO's espressif32@6.9.0 uses), for one board's build flags. No link. For when GitHub Actions can't
# run and PlatformIO's registry can't be reached: everything comes from GitHub releases. Set up once in /opt/esp:
#   xtensa-esp32s3-elf/  espressif/crosstool-NG release esp-2021r2-patch5 (xtensa-esp32s3-elf-gcc8_4_0, linux-amd64)
#   esp32-2.0.17/        espressif/arduino-esp32 release 2.0.17 (esp32-2.0.17.zip)
#   nimble/ radiolib/ aj/  git clones of h2zero/NimBLE-Arduino 1.4.3, jgromes/RadioLib 6.6.0, bblanchon/ArduinoJson v7.2.0
# Run: python3 -I firmware/laptop/compile-check.py <repo root> <env, e.g. esp32s3-n16r8> [file.cpp ...]
import re, subprocess, sys, os, glob, shlex
root, envname = sys.argv[1], sys.argv[2]
E = '/opt/esp'; core = E + '/esp32-2.0.17'; sdk = core + '/tools/sdk/esp32s3'
pt = open(core + '/platform.txt').read()
pre = re.search(r'^compiler\.cpreprocessor\.flags\.esp32s3=(.*)$', pt, re.M).group(1).replace('{compiler.sdk.path}', sdk)
cpp = re.search(r'^compiler\.cpp\.flags\.esp32s3=(.*)$', pt, re.M).group(1).replace('-std=gnu++11', '-std=gnu++17').replace('-MMD', '')
ini = open(root + '/firmware/platformio.ini').read()
sec = re.search(r'^\[env:' + re.escape(envname) + r'\]\n(.*?)(?=^\[|\Z)', ini, re.M | re.S).group(1)
mm = re.search(r'memory_type\s*=\s*(\S+)', sec); mem = mm.group(1) if mm else 'qio_qspi'
bf = re.search(r'build_flags\s*=\s*\n((?:[ \t]+.*\n?)+)', sec).group(1)
flags = []
# The shared [env] flags too (since 0.37.0 they turn on NimBLE extended advertising for the Bluetooth link).
envsec = re.search(r'^\[env\]\n(.*?)(?=^\[|\Z)', ini, re.M | re.S)
ebf = re.search(r'build_flags\s*=\s*\n((?:[ \t]+.*\n?)+)', envsec.group(1)) if envsec else None
for line in (ebf.group(1).splitlines() if ebf else []):
    line = line.strip()
    if line.startswith('-D'): flags += shlex.split(line)
for line in bf.splitlines():
    line = line.strip()
    if not line or line.startswith('${'): continue
    flags += shlex.split(line)
defs = ['-DF_CPU=240000000L', '-DARDUINO=10812', '-DARDUINO_ESP32S3_DEV', '-DARDUINO_ARCH_ESP32', '-DARDUINO_BOARD="ESP32S3_DEV"',
        '-DARDUINO_VARIANT="esp32s3"', '-DESP32', '-DCORE_DEBUG_LEVEL=0', '-DARDUINO_RUNNING_CORE=1', '-DARDUINO_EVENT_RUNNING_CORE=1',
        '-DARDUINO_USB_MSC_ON_BOOT=0', '-DARDUINO_USB_DFU_ON_BOOT=0', '-Wall']
if not any(f.startswith('-DARDUINO_USB_MODE') for f in flags): defs.append('-DARDUINO_USB_MODE=1')
if not any(f.startswith('-DARDUINO_USB_CDC_ON_BOOT') for f in flags): defs.append('-DARDUINO_USB_CDC_ON_BOOT=0')
inc = ['-I' + sdk + '/' + mem + '/include', '-I' + core + '/cores/esp32', '-I' + core + '/variants/esp32s3',
       '-I' + E + '/nimble/src', '-I' + E + '/radiolib/src', '-I' + E + '/aj/src', '-I' + root + '/firmware/src']
inc += ['-I' + d for d in sorted(glob.glob(core + '/libraries/*/src'))]
gpp = E + '/xtensa-esp32s3-elf/bin/xtensa-esp32s3-elf-g++'
out = '/tmp/fwcheck_' + envname; os.makedirs(out, exist_ok=True)
files = sys.argv[3:] or sorted(glob.glob(root + '/firmware/src/*.cpp'))
bad = 0
for f in files:
    pres = [('-DMBEDTLS_CONFIG_FILE="mbedtls/esp_config.h"' if t.startswith('-DMBEDTLS_CONFIG_FILE') else '-DIDF_VER="v4.4.7"' if t.startswith('-DIDF_VER') else t) for t in shlex.split(pre)]
    cmd = [gpp] + shlex.split(cpp) + pres + defs + flags + inc + ['-c', f, '-o', out + '/' + os.path.basename(f) + '.o']
    r = subprocess.run(cmd, capture_output=True, text=True)
    msgs = [l for l in r.stderr.splitlines() if (' error' in l or 'warning:' in l) and '/firmware/src/' in l]
    print(('OK  ' if r.returncode == 0 else 'ERR ') + os.path.basename(f) + ('' if not msgs else '  (%d messages)' % len(msgs)))
    if r.returncode:
        bad += 1
        print('\n'.join([l for l in r.stderr.splitlines() if 'error' in l][:40]))
    elif msgs:
        print('\n'.join(msgs[:20]))
sys.exit(1 if bad else 0)
