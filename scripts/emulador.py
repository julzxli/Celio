"""Recorre Celio en un emulador conectado y guarda una captura de cada pantalla.

    python3 scripts/emulador.py app-release.apk capturas/

El emulador hace de sí mismo: su propio `adbd` escucha en 127.0.0.1:5555, así que
la app se conecta a él como a cualquier otro dispositivo.
"""
import pathlib
import re
import subprocess
import sys
import time

apk, out = sys.argv[1], pathlib.Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
failures = []


def adb(*args, binary=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, timeout=45)
    except subprocess.TimeoutExpired:
        print("  adb tardó demasiado:", *args)
        return b"" if binary else ""
    return r.stdout if binary else r.stdout.decode(errors="replace")


def shot(name):
    print(time.strftime("%M:%S"), name)
    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))


def tree():
    xml = adb("shell", "uiautomator dump /data/local/tmp/ui.xml >/dev/null && cat /data/local/tmp/ui.xml")
    if "isn&apos;t responding" in xml or "isn't responding" in xml:
        at = find("Wait", xml)
        adb("shell", f"input tap {at[0]} {at[1]}")
    return xml


def find(text, xml):
    for node in re.findall(r"<node [^>]*>", xml):
        values = re.findall(r'(?:text|content-desc)="([^"]*)"', node)
        if any(re.fullmatch(text, v) for v in values):
            a = list(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups()))
            return (a[0] + a[2]) // 2, (a[1] + a[3]) // 2
    return None


def wait(text, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        at = find(text, tree())
        if at:
            print("  visto:", text)
            return at
    failures.append(text)
    print("  NO APARECE:", text)
    shot(f"fallo-{len(failures)}")
    return None


def tap(text, seconds=20):
    at = wait(text, seconds)
    if at:
        adb("shell", f"input tap {at[0]} {at[1]}")
        time.sleep(1)
    return at


def back():
    adb("shell", "input keyevent 4")
    time.sleep(0.8)


# Sin GPU, una pantalla más pequeña es la diferencia entre fluida e inservible.
adb("shell", "wm size 720x1560")
adb("shell", "wm density 300")
adb("shell", "settings put global hide_error_dialogs 1")
# Recién arrancado, el sistema sigue ocupado y tarda en responder.
time.sleep(45)
print(adb("install", "-r", apk))
adb("logcat", "-c")
adb("shell", "am start -W -n app.celio/.MainActivity")
wait("Sin conexión", 30)
time.sleep(1.5)
shot("01-inicio")
adb("shell", "am force-stop app.celio")
video = subprocess.Popen(["adb", "shell", "screenrecord --time-limit 12 /data/local/tmp/entrada.mp4"])
time.sleep(2)
adb("shell", "am start -W -n app.celio/.MainActivity")
video.wait()
adb("pull", "/data/local/tmp/entrada.mp4", str(out / "entrada.mp4"))
wait("Sin conexión", 30)
tap("Aspecto")
shot("02-aspecto")
tap("Tema Frambuesa")
tap("Oscuro")
shot("03-oscuro")
tap("Tema Pétalo")
tap("Claro")
back()

tap("Otro dispositivo")
field = wait(r"192\.168\.1\.20:5555")
if field:
    adb("shell", f"input tap {field[0]} {field[1]}")
    adb("shell", "input text 127.0.0.1:5555")
    time.sleep(1)
    shot("04-direccion")
    adb("shell", "input keyevent 111")
    # El título del selector y el botón se llaman igual: interesa el último.
    nodes = re.findall(r'text="Conectar"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tree())
    x1, y1, x2, y2 = map(int, nodes[-1])
    adb("shell", f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    time.sleep(3)
    shot("05-conectando")
    allow = find(r"(?i)allow|ok", tree())
    if allow:
        adb("shell", f"input tap {allow[0]} {allow[1]}")
wait("Desconectar", 40)
time.sleep(3)
shot("06-conectado")

tap("Explorar la red")
time.sleep(1)
shot("07-buscando")
wait(r"\d+ dispositivos? en .*", 60)
shot("08-red")
back()

tap("Apps")
time.sleep(4)
shot("09-apps")
tap("Del sistema")
tap("(?i)settings")
shot("10-app")
tap("Extraer APK")
wait(r"Descargas/Celio/.*", 60)
shot("11-extraida")

tap("Archivos")
wait("Download", 30)
shot("12-archivos")
tap("Download")
tap("Celio")
wait(r"Settings.*\.apk", 20)
shot("13-carpeta")

tap("Optimizar")
time.sleep(1)
shot("14-optimizar")
tap("Optimizar ahora")
wait(r"(.* recuperados|Las cachés ya estaban vacías)", 90)
shot("15-optimizado")

tap("Terminal")
tap("df -h")
time.sleep(3)
shot("16-terminal")
wait(r"/data.*|.*/data", 10)

crash = adb("logcat", "-d", "-s", "AndroidRuntime:E", "app.celio:E", "CelioLister:E")
(out / "errores.txt").write_text(crash + "\n\nNo apareció: " + ", ".join(failures))
print(crash)
if failures or "FATAL EXCEPTION" in crash:
    sys.exit(f"Fallos: {failures}")
