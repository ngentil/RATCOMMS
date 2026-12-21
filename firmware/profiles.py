# Board profiles as data (0.36.0): every board build's pins, light, LoRa and expanders from platformio.ini, for the
# app (board details, the Readings menu). Run after changing platformio.ini:
#   python3 firmware/profiles.py firmware/platformio.ini ratcomms/src/main/resources/app/ratcomms/boards.json
import json, re, sys
ini = open(sys.argv[1]).read()
out = []
for m in re.finditer(r'^\[env:(\S+)\]\n(.*?)(?=^\[|\Z)', ini, re.M | re.S):
    env, body = m.group(1), m.group(2)
    flags = dict()
    for k, v in re.findall(r'-D(RC_[A-Z0-9_]+)(?:=(\\"[^\\]*\\"|\S+))?', body):
        flags[k] = v.replace('\\"', '') if v else '1'
    if 'RC_BOARD' not in flags:
        continue
    fl = re.search(r'flash_size\s*=\s*(\d+)MB', body)
    p = {'id': flags['RC_BOARD'], 'env': env, 'flash_mb': int(fl.group(1)) if fl else 0, 'name': flags['RC_BOARD']}
    if 'RC_LED_PIN' in flags:
        p['led'] = {'pin': int(flags['RC_LED_PIN']), 'type': flags.get('RC_LED_TYPE', 'plain'), 'low': 'RC_LED_LOW' in flags}
    else:
        p['led'] = {'pin': -1, 'type': 'none', 'low': False}
    if 'RC_LORA_NSS' in flags:
        p['lora'] = {k: int(flags['RC_LORA_' + k.upper()]) for k in ['nss', 'sck', 'mosi', 'miso', 'rst', 'busy', 'dio1']}
        p['lora']['tcxo'] = float(flags.get('RC_LORA_TCXO', '0'))
    else:
        p['lora'] = {}
    if 'RC_EXPANDERS' in flags:
        p['i2c'] = {'sda': int(flags['RC_I2C_SDA']), 'scl': int(flags['RC_I2C_SCL'])}
        p['expanders'] = flags['RC_EXPANDERS']
    p.setdefault('expanders', '')
    p['forbidden'] = flags.get('RC_FORBIDDEN_PINS', '')
    p['ble_tag'] = flags.get('RC_BLE_TAG', 'S3')
    p['claim_button'] = int(flags.get('RC_CLAIM_BUTTON', '0'))
    p['idle_high'] = flags.get('RC_SPI_IDLE_HIGH', '')
    p['pin_low'] = flags.get('RC_PIN_LOW', '')
    # Item 47: real analog inputs ("pin" or "pin:name"), for the app's Readings menu. None on bare boards.
    p['analog'] = []
    for k, part in enumerate([x for x in flags.get('RC_ANALOG_IN', '').split(',') if x]):
        pin, _, name = part.partition(':')
        p['analog'].append({'pin': int(pin), 'name': name or 'Analog %d' % (k + 1)})
    out.append(p)
open(sys.argv[2], 'w').write(json.dumps({'profiles': out}, indent=1) + '\n')
print(len(out), 'profiles')
