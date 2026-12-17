#!/usr/bin/env python3
"""NinjaWatch Pi: a Raspberry Pi Zero 2 W with an RTL-SDR stick, decoding tire
pressure sensors (rtl_433) and aircraft (rtl_adsb, or dump1090 if installed),
logging everything to its SD card, and handing it to the NinjaWatch tablet
app over Bluetooth Low Energy.

One stick tunes one frequency at a time, so in BOTH it takes turns: planes
for 30 seconds, tires for 60, like the app's own SDR RADIO.

Over Bluetooth it is a GATT peripheral named "NinjaWatch Pi":
  service  8f3a0001-6a1d-4c2e-9b7a-6e696e6a6150
  events   ...0002  notify: text lines, '\\n' ended, cut to the link's size
  commands ...0003  write:  MODE PLANES|TIRES|BOTH, FREQ 315|433.92, MTU n
Lines:
  A *8d4840d6202cc371c32ce0576098;   an aircraft message (Mode S, hex)
  T {...}                            one rtl_433 JSON line (tires and others)
  S {...}                            status, every 10 seconds
Logs: /var/lib/ninjawatch/logs/YYYYMMDD-tires.jsonl and -planes.txt, 30 days.
"""
import json
import os
import queue
import shutil
import signal
import subprocess
import sys
import threading
import time

SERVICE = "8f3a0001-6a1d-4c2e-9b7a-6e696e6a6150"
EVENTS = "8f3a0002-6a1d-4c2e-9b7a-6e696e6a6150"
COMMANDS = "8f3a0003-6a1d-4c2e-9b7a-6e696e6a6150"
NAME = "NinjaWatch Pi"

HOME = os.environ.get("NINJAWATCH_HOME", "/var/lib/ninjawatch")
LOGS = os.path.join(HOME, "logs")
STATE = os.path.join(HOME, "state.json")
KEEP_DAYS = 30
PLANE_S, TIRE_S = 30, 60

out = queue.Queue(maxsize=5000)          # lines for the tablet
counts = {"planes": 0, "tires": 0, "other": 0}
radio = {"tuned": "", "ok": False, "why": "starting"}


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


# ---- settings ------------------------------------------------------------------------
def load_state():
    try:
        with open(STATE) as f:
            s = json.load(f)
    except Exception:
        s = {}
    mode = s.get("mode", "BOTH")
    freq = s.get("freq", 315.0)
    return {"mode": mode if mode in ("PLANES", "TIRES", "BOTH") else "BOTH",
            "freq": freq if freq in (315.0, 433.92) else 315.0}


state = load_state()
state_changed = threading.Event()


def save_state():
    os.makedirs(HOME, exist_ok=True)
    tmp = STATE + ".tmp"
    with open(tmp, "w") as f:
        json.dump(state, f)
    os.replace(tmp, STATE)


def command(text):
    """One command from the tablet. Returns a reply line, or None."""
    parts = text.strip().split()
    if not parts:
        return None
    word = parts[0].upper()
    if word == "MODE" and len(parts) == 2 and parts[1].upper() in ("PLANES", "TIRES", "BOTH"):
        if state["mode"] != parts[1].upper():
            state["mode"] = parts[1].upper(); save_state(); state_changed.set()
    elif word == "FREQ" and len(parts) == 2:
        try:
            f = float(parts[1])
        except ValueError:
            return None
        if f in (315.0, 433.92) and state["freq"] != f:
            state["freq"] = f; save_state(); state_changed.set()
    elif word == "MTU" and len(parts) == 2 and parts[1].isdigit():
        link.mtu = max(23, min(517, int(parts[1])))
    return None


# ---- logs ------------------------------------------------------------------------------
_files = {}


def write_log(kind, line):
    day = time.strftime("%Y%m%d")
    key = (day, kind)
    f = _files.get(key)
    if f is None:
        for k in list(_files):
            if k[0] != day:
                _files.pop(k).close()
        os.makedirs(LOGS, exist_ok=True)
        f = open(os.path.join(LOGS, f"{day}-{kind}"), "a", buffering=1)
        _files[key] = f
    f.write(line + "\n")


def prune_logs():
    cut = time.time() - KEEP_DAYS * 86400
    try:
        for n in os.listdir(LOGS):
            p = os.path.join(LOGS, n)
            if os.path.getmtime(p) < cut:
                os.remove(p)
    except FileNotFoundError:
        pass


def emit(line):
    try:
        out.put_nowait(line)
    except queue.Full:
        pass   # the tablet isn't keeping up or isn't there: the log has it


# ---- the radio -----------------------------------------------------------------------------
def plane_cmd():
    if shutil.which("dump1090-mutability"):
        return ["dump1090-mutability", "--raw", "--quiet"]
    if shutil.which("dump1090"):
        return ["dump1090", "--raw", "--quiet"]
    return ["rtl_adsb"]


def tire_cmd():
    return ["rtl_433", "-f", f"{state['freq']}M", "-F", "json", "-M", "level", "-M", "time:unix"]


def handle_plane(line):
    line = line.strip()
    if not (line.startswith("*") and line.endswith(";")):
        return
    hexpart = line[1:-1]
    if len(hexpart) != 28:     # only the long (112-bit) messages carry positions and names
        return
    counts["planes"] += 1
    write_log("planes.txt", f"{int(time.time())} {line}")
    emit("A " + line.lower())


def handle_rtl433(line):
    line = line.strip()
    if not line.startswith("{"):
        return
    try:
        j = json.loads(line)
    except ValueError:
        return
    model = str(j.get("model", ""))
    if j.get("type") == "TPMS" or "tpms" in model.lower():
        counts["tires"] += 1
    else:
        counts["other"] += 1
    write_log("tires.jsonl", line)
    emit("T " + json.dumps(j, separators=(",", ":")))


def run_for(cmd, handler, seconds):
    """Run one decoder for up to `seconds`, or until the settings change."""
    try:
        p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
    except FileNotFoundError:
        radio.update(ok=False, why=f"{cmd[0]} is not installed: run install.sh again")
        time.sleep(10); return
    err = []

    def drain_err():
        for l in p.stderr:
            err.append(l.strip())
            del err[:-5]
    threading.Thread(target=drain_err, daemon=True).start()
    radio.update(ok=True, why="")

    def read():
        for l in p.stdout:
            handler(l)
    t = threading.Thread(target=read, daemon=True)
    t.start()
    end = time.time() + seconds
    while time.time() < end and p.poll() is None and not state_changed.is_set():
        time.sleep(0.25)
    if p.poll() is None:
        p.send_signal(signal.SIGINT)
        try:
            p.wait(5)
        except subprocess.TimeoutExpired:
            p.kill(); p.wait()
    elif time.time() < end - 1:
        # It quit by itself: usually no stick, or the stick is busy.
        msg = " ".join(err)[-160:]
        nodev = "No supported devices" in msg or "No matching devices" in msg or "Failed to open" in msg or "usb_open error" in msg
        radio.update(ok=False, why="no SDR stick found: plug it into the hub" if nodev else (msg or f"{cmd[0]} stopped"))
        time.sleep(5)


def radio_loop():
    turn = 0
    while True:
        state_changed.clear()
        mode = state["mode"]
        want = mode if mode != "BOTH" else ("PLANES" if turn % 2 == 0 else "TIRES")
        turn += 1
        radio["tuned"] = want
        if want == "PLANES":
            run_for(plane_cmd(), handle_plane, PLANE_S if mode == "BOTH" else 3600)
        else:
            run_for(tire_cmd(), handle_rtl433, TIRE_S if mode == "BOTH" else 3600)


def cpu_temp():
    try:
        with open("/sys/class/thermal/thermal_zone0/temp") as f:
            return round(int(f.read()) / 1000)
    except Exception:
        return None


def throttled():
    """The Pi's own power warning: 'low voltage' is the usual one on a weak supply."""
    try:
        r = subprocess.run(["vcgencmd", "get_throttled"], capture_output=True, text=True, timeout=3).stdout
        v = int(r.strip().split("=")[1], 16)
        return bool(v & 0x1)
    except Exception:
        return None


def status():
    du = shutil.disk_usage(HOME if os.path.isdir(HOME) else "/")
    s = {"mode": state["mode"], "freq": state["freq"], "tuned": radio["tuned"], "ok": radio["ok"], "why": radio["why"],
         "planes": counts["planes"], "tires": counts["tires"], "other": counts["other"], "temp": cpu_temp(),
         "lowv": throttled(), "freeMB": du.free // 1048576, "up": int(time.monotonic())}
    return "S " + json.dumps(s, separators=(",", ":"))


def status_loop():
    n = 0
    while True:
        emit(status())
        n += 1
        if n % 360 == 0:
            prune_logs()
        time.sleep(10)


# ---- Bluetooth: the GATT server (BlueZ over D-Bus) -------------------------------------------
class Link:
    mtu = 23            # until the tablet says what it got
    notifying = False

    def chunks(self, data: bytes):
        size = max(20, self.mtu - 3)
        return [data[i:i + size] for i in range(0, len(data), size)]


link = Link()


def bluetooth_main():
    import dbus
    import dbus.exceptions
    import dbus.mainloop.glib
    import dbus.service
    from gi.repository import GLib

    BLUEZ = "org.bluez"
    GATT_MGR = "org.bluez.GattManager1"
    ADV_MGR = "org.bluez.LEAdvertisingManager1"
    PROPS = "org.freedesktop.DBus.Properties"
    OBJMGR = "org.freedesktop.DBus.ObjectManager"
    SVC_IF, CHR_IF, ADV_IF = "org.bluez.GattService1", "org.bluez.GattCharacteristic1", "org.bluez.LEAdvertisement1"

    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    # NINJAWATCH_BUS=session: for the desktop test against a stand-in BlueZ.
    bus = dbus.SessionBus() if os.environ.get("NINJAWATCH_BUS") == "session" else dbus.SystemBus()

    def adapter_path():
        om = dbus.Interface(bus.get_object(BLUEZ, "/"), OBJMGR)
        for path, ifaces in om.GetManagedObjects().items():
            if GATT_MGR in ifaces and ADV_MGR in ifaces:
                return path
        return None

    class Application(dbus.service.Object):
        def __init__(self):
            self.path = "/org/ninjawatch"
            self.services = []
            dbus.service.Object.__init__(self, bus, self.path)

        @dbus.service.method(OBJMGR, out_signature="a{oa{sa{sv}}}")
        def GetManagedObjects(self):
            r = {}
            for s in self.services:
                r[s.path] = s.props()
                for c in s.chars:
                    r[c.path] = c.props()
            return r

    class Service(dbus.service.Object):
        def __init__(self, index, uuid):
            self.path = f"/org/ninjawatch/service{index}"
            self.uuid = uuid
            self.chars = []
            dbus.service.Object.__init__(self, bus, self.path)

        def props(self):
            return {SVC_IF: {"UUID": self.uuid, "Primary": True,
                             "Characteristics": dbus.Array([c.path for c in self.chars], signature="o")}}

        @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
        def GetAll(self, iface):
            return self.props()[SVC_IF]

    class Characteristic(dbus.service.Object):
        def __init__(self, service, index, uuid, flags):
            self.path = f"{service.path}/char{index}"
            self.uuid, self.flags, self.service = uuid, flags, service
            self.value = []
            dbus.service.Object.__init__(self, bus, self.path)

        def props(self):
            return {CHR_IF: {"Service": self.service.path, "UUID": self.uuid,
                             "Flags": dbus.Array(self.flags, signature="s")}}

        @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
        def GetAll(self, iface):
            return self.props()[CHR_IF]

        @dbus.service.method(CHR_IF, in_signature="a{sv}", out_signature="ay")
        def ReadValue(self, options):
            return dbus.Array(self.value, signature="y")

        @dbus.service.method(CHR_IF, in_signature="aya{sv}")
        def WriteValue(self, value, options):
            pass

        @dbus.service.method(CHR_IF)
        def StartNotify(self):
            pass

        @dbus.service.method(CHR_IF)
        def StopNotify(self):
            pass

        @dbus.service.signal(PROPS, signature="sa{sv}as")
        def PropertiesChanged(self, interface, changed, invalidated):
            pass

    # The subclasses below override ReadValue / WriteValue / StartNotify /
    # StopNotify without the decorator, as BlueZ's example-gatt-server does:
    # dbus-python takes the signature from the base class and calls the override.
    class Events(Characteristic):
        def __init__(self, service):
            Characteristic.__init__(self, service, 0, EVENTS, ["notify", "read"])
            self.value = list(status().encode())

        def StartNotify(self):
            if not link.notifying:
                link.notifying = True
                log("tablet connected")
                emit(status())

        def StopNotify(self):
            link.notifying = False
            link.mtu = 23
            log("tablet disconnected")

        def send(self, data: bytes):
            for c in link.chunks(data):
                self.PropertiesChanged(CHR_IF, {"Value": dbus.Array([dbus.Byte(b) for b in c], signature="y")}, [])

    class Commands(Characteristic):
        def __init__(self, service):
            Characteristic.__init__(self, service, 1, COMMANDS, ["write", "write-without-response"])
            self.buf = b""

        def WriteValue(self, value, options):
            self.buf += bytes(value)
            while b"\n" in self.buf:
                line, self.buf = self.buf.split(b"\n", 1)
                reply = command(line.decode("utf-8", "replace"))
                if reply:
                    emit(reply)
            if len(self.buf) > 200:
                command(self.buf.decode("utf-8", "replace")); self.buf = b""

    class Advert(dbus.service.Object):
        def __init__(self):
            self.path = "/org/ninjawatch/advert0"
            dbus.service.Object.__init__(self, bus, self.path)

        @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
        def GetAll(self, iface):
            # The 128-bit service ID alone: with the name too it passes the 31 bytes
            # an advert holds. The tablet looks for the service, not the name.
            return {"Type": "peripheral", "ServiceUUIDs": dbus.Array([SERVICE], signature="s")}

        @dbus.service.method(ADV_IF)
        def Release(self):
            pass

    path = None
    while path is None:
        path = adapter_path()
        if path is None:
            log("waiting for the Bluetooth adapter...")
            time.sleep(5)
    adapter = bus.get_object(BLUEZ, path)
    props = dbus.Interface(adapter, PROPS)
    props.Set("org.bluez.Adapter1", "Powered", dbus.Boolean(True))
    try:
        props.Set("org.bluez.Adapter1", "Alias", dbus.String(NAME))
    except dbus.exceptions.DBusException:
        pass

    app = Application()
    svc = Service(0, SERVICE)
    events = Events(svc)
    svc.chars = [events, Commands(svc)]
    app.services = [svc]
    adv = Advert()
    loop = GLib.MainLoop()

    def ok(*a):
        log("Bluetooth ready: advertising as " + NAME)

    def fail(e):
        log(f"Bluetooth registration failed: {e}")
        loop.quit()

    dbus.Interface(adapter, GATT_MGR).RegisterApplication(app.path, {}, reply_handler=ok, error_handler=fail)
    dbus.Interface(adapter, ADV_MGR).RegisterAdvertisement(adv.path, {}, reply_handler=lambda: None, error_handler=fail)

    def pump():
        # Batch what's waiting into one write: planes come in tens a second.
        if not link.notifying:
            while out.qsize() > 1000:
                try:
                    out.get_nowait()
                except queue.Empty:
                    break
            return True
        batch, size = [], 0
        while size < 2000:
            try:
                line = out.get_nowait()
            except queue.Empty:
                break
            batch.append(line); size += len(line) + 1
        if batch:
            data = ("\n".join(batch) + "\n").encode()
            events.value = list(data[-200:])
            events.send(data)
        return True

    GLib.timeout_add(100, pump)
    loop.run()
    return 1


def main():
    os.makedirs(LOGS, exist_ok=True)
    log(f"NinjaWatch Pi starting: mode {state['mode']}, tires on {state['freq']} MHz, logs in {LOGS}")
    threading.Thread(target=radio_loop, daemon=True).start()
    threading.Thread(target=status_loop, daemon=True).start()
    if "--no-bluetooth" in sys.argv:
        while True:   # radio and logs only (testing)
            try:
                print(out.get(timeout=1), flush=True)
            except queue.Empty:
                pass
    sys.exit(bluetooth_main())


if __name__ == "__main__":
    main()
