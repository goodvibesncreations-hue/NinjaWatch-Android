# NinjaWatch Pi

A Raspberry Pi Zero 2 W with an RTL-SDR stick (a NooElec NESDR, an RTL-SDR
Blog V4 or similar) that decodes **tire pressure sensors** and **aircraft**,
logs everything to its SD card, and sends it to the NinjaWatch tablet app over
**Bluetooth**: no internet, and no USB stick on the tablet.

## Parts

- Raspberry Pi Zero 2 W (the WH has its header already soldered)
- microSD card, 16 GB or more
- micro-USB OTG hub, ideally one with its own power input
- 5 V 2.5 A micro-USB supply, a power bank, or the car's USB
- the SDR stick and its antenna

## Setup

1. Flash **Raspberry Pi OS Lite (64-bit)** with Raspberry Pi Imager. In its
   settings: a username and password, **SSH on**, and your home WiFi.
2. Plug the SDR stick into the hub, the hub into the Pi's **USB** port (not
   PWR IN). Power it up and give it two minutes.
3. Log in over SSH (from a computer, or a phone app such as Termius) and run:

   ```
   curl -fsSL https://raw.githubusercontent.com/goodvibesncreations-hue/NinjaWatch-Android/main/pi/install.sh | sudo bash
   ```

4. In NinjaWatch: **MORE → PI LINK → CONNECT**. From then on it starts by
   itself on every power-up and needs no WiFi.

## What it does

- **BOTH** (the default) takes turns: planes for 30 seconds, tires for 60.
  PLANES or TIRES only listens for one. The tablet's PI LINK page sets this.
- Tire sensors at **315 MHz** (most US cars) or **433.92 MHz**.
- Planes with `dump1090-mutability` when the OS still packages it, else
  `rtl_adsb` (simpler, hears fewer planes).
- Logs: `/var/lib/ninjawatch/logs/YYYYMMDD-tires.jsonl` (rtl_433's JSON) and
  `YYYYMMDD-planes.txt` (raw Mode S), kept 30 days.
- Watch it: `journalctl -u ninjawatch-pi -f`

## Bluetooth protocol

GATT service `8f3a0001-6a1d-4c2e-9b7a-6e696e6a6150`:

| characteristic | | |
|---|---|---|
| `8f3a0002-…` | notify, read | text lines, `\n` ended, cut to the link's MTU |
| `8f3a0003-…` | write | `MODE PLANES\|TIRES\|BOTH`, `FREQ 315\|433.92`, `MTU n` |

Lines: `A *8d…;` one aircraft message (112-bit Mode S, hex); `T {…}` one
rtl_433 JSON line; `S {…}` status every 10 s (mode, what it's tuned to,
counts, CPU temperature, low-voltage warning, free space, uptime).

The connection isn't paired or encrypted: anyone within Bluetooth range could
read the same tire and plane data the radio hears anyway.
