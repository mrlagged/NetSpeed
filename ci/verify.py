"""Smoke test only on the fresh CI emulator. Run from the repository root."""
from pathlib import Path
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = 'io.github.mrlagged.netspeed'
OUT = Path('evidence')


def adb(*args, timeout=35):
    return subprocess.check_output(['adb', *args], timeout=timeout)


def shell(*args, timeout=35):
    return adb('shell', *args, timeout=timeout).decode().strip()


def screen(name):
    time.sleep(0.7)
    png = adb('exec-out', 'screencap', '-p')
    if not png.startswith(b'\x89PNG\r\n\x1a\n'):
        raise RuntimeError('Captura inválida: ' + name)
    (OUT / (name + '.png')).write_bytes(png)
    print(name, len(png), flush=True)


def control(view, text=None):
    for _ in range(5):
        shell('uiautomator', 'dump', '/sdcard/screen.xml')
        tree = ET.fromstring(adb('exec-out', 'cat', '/sdcard/screen.xml'))
        for node in tree.iter('node'):
            if node.get('resource-id') == PKG + ':id/' + view:
                if text is None or node.get('text') == text:
                    return node
        time.sleep(0.5)
    raise RuntimeError(f'Controle ausente: {view} {text}')


def tap(view, text=None):
    node = control(view, text)
    x, y, right, bottom = map(int, re.findall(r'\d+', node.attrib['bounds']))
    shell('input', 'tap', str((x + right) // 2), str((y + bottom) // 2))


def launch():
    print(shell('am', 'start', '-W', '-n', PKG + '/.MainActivity'))
    control('settings')


def test():
    for apk in ['out/NetSpeed-0.1.0-debug.apk',
                'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
        print(adb('install', '-r', apk, timeout=90).decode())
    report = shell('am', 'instrument', '-w', PKG + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
    (OUT / 'instrumentation.txt').write_text(report)
    print(report, flush=True)
    passed = bool(re.search(r'OK \(12 tests\)', report)) and 'FAILURES!!!' not in report
    shell('am', 'force-stop', PKG)
    shell('cmd', 'uimode', 'night', 'no')
    launch()
    control('toggle', 'Iniciar notificação')
    screen('01-painel')
    tap('settings')
    control('themeChoice')
    screen('02-ajustes')
    shell('input', 'swipe', '500', '1600', '500', '320', '450')
    screen('03-plano')
    shell('am', 'force-stop', PKG)
    shell('cmd', 'uimode', 'night', 'yes')
    shell('pm', 'grant', PKG, 'android.permission.POST_NOTIFICATIONS')
    launch()
    tap('toggle', 'Iniciar notificação')
    control('toggle', 'Parar notificação')
    time.sleep(2)
    screen('04-escuro')
    shell('input', 'keyevent', 'KEYCODE_HOME')
    time.sleep(1)
    service = shell('dumpsys', 'activity', 'services', PKG)
    if 'SpeedService' not in service or 'isForeground=true' not in service:
        raise RuntimeError('Serviço fora do primeiro plano após Home')
    screen('05a-inicio')
    # Não aceitar uma captura do launcher como prova da notificação.
    for attempt in range(3):
        if attempt == 0:
            shell('cmd', 'statusbar', 'expand-notifications')
        else:
            shell('input', 'keyevent', 'KEYCODE_HOME')
            time.sleep(0.7)
            shell('input', 'swipe', '230', '1', '230', '1850', '500')
        time.sleep(1.5)
        shell('rm', '-f', '/sdcard/shade.xml')
        shell('uiautomator', 'dump', '/sdcard/shade.xml')
        if shell('test', '-s', '/sdcard/shade.xml', '&&', 'echo', 'ready') != 'ready':
            continue
        tree = ET.fromstring(adb('exec-out', 'cat', '/sdcard/shade.xml'))
        labels = [n.get('text', '') for n in tree.iter('node')
                  if n.get('package') == 'com.android.systemui']
        if any('Dados móveis' in label for label in labels):
            screen('05b-notificacao')
            break
    else:
        raise RuntimeError('Cortina não confirmou a notificação de dados móveis')
    shell('cmd', 'statusbar', 'collapse')
    shell('input', 'keyevent', 'KEYCODE_HOME')
    launch()
    tap('toggle', 'Parar notificação')
    control('toggle', 'Iniciar notificação')
    if 'isForeground=true' in shell('dumpsys', 'activity', 'services', PKG):
        raise RuntimeError('Serviço ainda ativo após Parar')
    shell('settings', 'put', 'system', 'accelerometer_rotation', '0')
    shell('settings', 'put', 'system', 'user_rotation', '1')
    time.sleep(1)
    control('settings')
    screen('06-paisagem')
    shell('input', 'swipe', '1120', '820', '1120', '440', '800')
    time.sleep(0.7)
    button = control('toggle', 'Iniciar notificação')
    _, top, _, bottom = map(int, re.findall(r'\d+', button.attrib['bounds']))
    if top < 60 or bottom > 1020 or bottom - top < 90:
        raise RuntimeError('Botão não ficou visível após rolar em paisagem no Pixel 6')
    screen('07-paisagem-rolagem')
    tap('toggle', 'Iniciar notificação')
    control('toggle', 'Parar notificação')
    tap('toggle', 'Parar notificação')
    control('toggle', 'Iniciar notificação')
    if not passed:
        raise RuntimeError('Verifique o relatório dos testes instrumentados')


if __name__ == '__main__':
    if os.getenv('GITHUB_ACTIONS') != 'true' or shell('getprop', 'ro.kernel.qemu') != '1':
        raise SystemExit('Requer o emulador descartável do GitHub Actions')
    OUT.mkdir(exist_ok=True)
    (OUT / 'commit.txt').write_text(os.environ['GITHUB_SHA'] + '\n')
    try:
        test()
    except Exception:
        (OUT / 'crash.txt').write_bytes(adb('logcat', '-d', '-b', 'crash'))
        screen('falha')
        raise
