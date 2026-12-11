package com.ninjawatch.app

// What a detection is. The same list, in the same order, as the NinjaWatch
// firmware's DetectionType, so the two can share signature tables and, later,
// talk to each other.
enum class DType(
    val label: String,
    val color: Int,
    val serious: Boolean,      // worth an alert and a notification by default
    val onByDefault: Boolean,  // shown at all unless switched on
    val about: String,
) {
    UNKNOWN("UNKNOWN", 0xFF888888.toInt(), false, false, ""),
    FLOCK("FLOCK", 0xFFFF2D78.toInt(), true, true,
        "Flock Safety license-plate camera, or its solar battery pack. These photograph every passing car and keep the record."),
    AXON("BODY CAM", 0xFFFF5555.toInt(), true, true,
        "A police body camera or other Axon/TASER equipment, or another maker's body camera."),
    META("GLASSES", 0xFFB967FF.toInt(), true, true,
        "Camera glasses: Ray-Ban Meta, Snap Spectacles and similar. Someone nearby may be recording."),
    SKIMMER("SKIMMER", 0xFFFF0000.toInt(), true, true,
        "A Bluetooth module of the kind card skimmers hide in gas pumps and ATMs (HC-05, HC-06, RN42). Check the card reader before you pay."),
    RAVEN("GUNSHOT SENSOR", 0xFFFFA500.toInt(), true, true,
        "A Raven or ShotSpotter gunshot detection sensor. These listen to the street."),
    AIRTAG("AIRTAG", 0xFFFFFFFF.toInt(), true, true,
        "An Apple AirTag or Find My tracker. If it follows you from place to place and is not yours, someone may be tracking you."),
    DRONE("DRONE", 0xFF00FFF5.toInt(), true, true,
        "A drone: its Remote ID broadcast, its maker's radio, or the WiFi network it flies on."),
    ALPR("PLATE READER", 0xFFFF2D78.toInt(), true, true,
        "An automatic license plate reader (Motorola Solutions/Vigilant, Genetec)."),
    CAMERA("CAMERA", 0xFF01CDFE.toInt(), false, true,
        "A WiFi camera: security, hidden, dash or doorbell camera, by its maker."),
    SAMSUNG_TAG("SMARTTAG", 0xFFFFFFFF.toInt(), true, true,
        "A Samsung Galaxy SmartTag tracker."),
    GOOGLE_TAG("TRACKER", 0xFFFFFFFF.toInt(), true, true,
        "A Google Find Hub tracker (Chipolo, Pebblebee, Moto Tag) or another tracker following the unwanted-tracking standard."),
    TILE("TILE", 0xFFFFFFFF.toInt(), true, true,
        "A Tile Bluetooth tracker."),
    RING("RING CAM", 0xFF01CDFE.toInt(), false, true,
        "A Ring doorbell or camera."),
    DEAUTH("DEAUTH", 0xFFFF0000.toInt(), true, true,
        "A WiFi deauthentication flood: someone knocking devices off a network. (The NinjaWatch board can see these; a tablet cannot.)"),
    EVILTWIN("EVIL TWIN", 0xFFFF0000.toInt(), true, true,
        "One network name broadcast by two access points that disagree about security: a possible fake hotspot set up to catch passwords."),
    IBEACON("BEACON", 0xFF888888.toInt(), false, false,
        "A retail proximity beacon. Shops use them to track phones through a store."),
    HACKER("HACKER", 0xFF00FF88.toInt(), true, true,
        "A wireless hacking tool: Flipper Zero, WiFi Pineapple, Pwnagotchi, an ESP deauther."),
    LORAWAN("LORAWAN", 0xFF888888.toInt(), false, false, "A LoRaWAN network."),
    MINE("MY ALERT", 0xFFFFFB96.toInt(), true, true,
        "A WiFi network whose name matches one of your own alert words."),
    LISTENER("SPEAKER", 0xFFFFA500.toInt(), false, false,
        "A smart speaker with microphones (Sonos, HomePod, a Google speaker in setup)."),
    TPMS("TIRE SENSOR", 0xFF7CFC00.toInt(), false, true,
        "A car's tire-pressure sensor, heard by the SDR stick. Each one sends a fixed ID that never changes, so the same car turning up in several places with you is worth knowing about.");

    companion object {
        val CATALOGUE: List<DType> = values().filter { it != UNKNOWN && it != LORAWAN }
    }
}

enum class Conf(val pct: Int, val label: String) {
    HIGH(90, "HIGH"), MED(60, "MED"), LOW(30, "LOW");
}

fun confidenceFor(t: DType): Conf = when (t) {
    DType.FLOCK, DType.AXON, DType.SKIMMER, DType.CAMERA, DType.SAMSUNG_TAG, DType.TILE,
    DType.RING, DType.IBEACON, DType.EVILTWIN, DType.MINE -> Conf.HIGH
    DType.META, DType.RAVEN, DType.AIRTAG, DType.DRONE, DType.ALPR, DType.GOOGLE_TAG,
    DType.DEAUTH, DType.HACKER, DType.LORAWAN, DType.LISTENER -> Conf.MED
    DType.TPMS -> Conf.HIGH
    else -> Conf.LOW
}
