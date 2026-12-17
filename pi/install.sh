#!/bin/bash
# NinjaWatch Pi: one-command setup on Raspberry Pi OS (Bookworm or later,
# Lite is fine) on a Pi Zero 2 W. Run on the Pi:
#
#   curl -fsSL https://raw.githubusercontent.com/goodvibesncreations-hue/NinjaWatch-Android/main/pi/install.sh | sudo bash
#
# Installs the SDR tools (rtl-sdr's rtl_adsb, rtl_433), Bluetooth (BlueZ),
# and the NinjaWatch Pi service, which starts on every power-up.
set -euo pipefail
REPO="https://raw.githubusercontent.com/goodvibesncreations-hue/NinjaWatch-Android/main/pi"

if [ "$(id -u)" != 0 ]; then echo "Run it with sudo."; exit 1; fi
say() { printf '\n\033[1;35m== %s\033[0m\n' "$*"; }

say "Installing packages (a few minutes on a Zero 2 W)"
apt-get update -q
apt-get install -y -q rtl-sdr bluez python3-dbus python3-gi curl ca-certificates
# rtl_433: the packaged one when there is one, otherwise built from source.
if ! apt-get install -y -q rtl-433 2>/dev/null; then
  say "Building rtl_433 from source (about 15 minutes, once)"
  apt-get install -y -q git cmake build-essential librtlsdr-dev libusb-1.0-0-dev pkg-config
  rm -rf /tmp/rtl_433
  git clone --depth 1 --branch 25.12 https://github.com/merbanan/rtl_433 /tmp/rtl_433
  cmake -S /tmp/rtl_433 -B /tmp/rtl_433/build -DCMAKE_BUILD_TYPE=Release -DENABLE_SOAPYSDR=OFF -DBUILD_TESTING=OFF
  cmake --build /tmp/rtl_433/build -j2
  cmake --install /tmp/rtl_433/build
  rm -rf /tmp/rtl_433
fi
command -v rtl_433 >/dev/null || { echo "rtl_433 didn't install."; exit 1; }
# A better plane decoder, if this release still packages one; rtl_adsb otherwise.
apt-get install -y -q dump1090-mutability 2>/dev/null || true

say "Keeping the TV driver off the SDR stick"
cat > /etc/modprobe.d/ninjawatch-rtlsdr.conf <<'EOF'
blacklist dvb_usb_rtl28xxu
blacklist rtl2832
blacklist rtl2830
EOF
modprobe -r dvb_usb_rtl28xxu 2>/dev/null || true
# dump1090-mutability installs its own always-on service: NinjaWatch runs it itself.
systemctl disable --now dump1090-mutability 2>/dev/null || true

say "Installing NinjaWatch Pi"
install -d /opt/ninjawatch /var/lib/ninjawatch/logs
if [ -f "$(dirname "$0")/ninjawatch_pi.py" ] && [ "$0" != "bash" ]; then
  install -m 755 "$(dirname "$0")/ninjawatch_pi.py" /opt/ninjawatch/ninjawatch_pi.py
else
  curl -fsSL "$REPO/ninjawatch_pi.py" -o /opt/ninjawatch/ninjawatch_pi.py
  chmod 755 /opt/ninjawatch/ninjawatch_pi.py
fi

cat > /etc/systemd/system/ninjawatch-pi.service <<'EOF'
[Unit]
Description=NinjaWatch Pi: tire sensors and planes for the NinjaWatch tablet app
After=bluetooth.service
Wants=bluetooth.service

[Service]
ExecStart=/usr/bin/python3 /opt/ninjawatch/ninjawatch_pi.py
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF

systemctl enable --now bluetooth
systemctl daemon-reload
systemctl enable ninjawatch-pi
systemctl restart ninjawatch-pi
sleep 3

say "Done"
systemctl --no-pager --lines=5 status ninjawatch-pi || true
cat <<'EOF'

NinjaWatch Pi is running and starts by itself on every power-up.
On the tablet: NinjaWatch -> MORE -> PI LINK -> CONNECT.

  See what it's doing:   journalctl -u ninjawatch-pi -f
  Its logs:              /var/lib/ninjawatch/logs
  Update it:             run this same install command again
EOF
