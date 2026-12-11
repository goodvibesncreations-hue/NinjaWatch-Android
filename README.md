# NinjaWatch for Android

The NinjaWatch surveillance detector as an Android app for tablets and phones, guarded by the same clan of seven ninjas as the [NinjaWatch board](https://github.com/goodvibesncreations-hue/NinjaWatch).

## Install

Open the latest **Release** (right-hand side of this page) on your Android device and tap **NinjaWatch.apk**. If Android asks, allow your browser to install unknown apps. Each new build installs over the last one and keeps your log and settings. Android 8 or later.

Every push to `main` builds a new APK on GitHub and publishes it as a Release.

## What it does

- **Bluetooth LE**, all the time:
  - Flock cameras and battery packs
  - Axon and other body cameras
  - Camera glasses (Ray-Ban Meta, Snap)
  - AirTags, SmartTags, Tile and Google Find Hub trackers, including whether a tag is away from its owner
  - Remote ID drones, decoded: serial number, position, and the pilot's position
  - Flipper Zero
  - Raven gunshot sensors
  - Retail beacons and smart speakers (both optional)
- **Classic Bluetooth**, once a minute: HC-05/HC-06/RN42 card-skimmer modules.
- **WiFi** access points:
  - Camera, dashcam and doorbell makers, from 300+ hardware IDs
  - Flock, Axon and drone hotspots
  - WiFi Pineapple, deauthers and Pwnagotchi
  - Remote ID in WiFi beacons
  - Fake "evil twin" hotspots
  - Your own alert words
- **Following you**: a tracker seen in three places with you, about 500 m apart, raises an alert.
- **Sky radar**: aircraft from ADSB.lol on a radar scope with flight paths. It flags military, special-use (police and government), helicopters, emergencies and low passes, with background alerts.
- **Watch and mute** any device, and **export** the log as CSV or JSON.

The detection lists are generated from the NinjaWatch firmware (`tools/gen_signatures.py`), so the tablet and the board recognise the same devices.

### What a tablet can't do

Android shows apps WiFi access points only. Unlike the NinjaWatch board, the app can't see devices that join someone else's network, or WiFi attack (deauth) floods.

Android also limits WiFi scans to 4 every 2 minutes. You can lift that limit in Developer options: turn off **Wi-Fi scan throttling**.

Bluetooth scanning pauses while the screen is off on most devices.

## Before selling

The signing key is in this repository (`app/ninjawatch.keystore`), so anyone could build an update that installs over yours. Before you sell, create a new key, keep it out of the repository (as a GitHub secret), and sign releases with that.

## Credits and license

The detection rules come from **SquachWatch-CYD** by skizzophrenic and contributors (GPL-3.0), by way of the NinjaWatch firmware, so this app is GPL-3.0 too. Aircraft data comes from [ADSB.lol](https://adsb.lol) under the ODbL.
