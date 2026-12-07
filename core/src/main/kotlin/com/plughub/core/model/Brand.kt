package com.plughub.core.model

import kotlinx.serialization.Serializable

/** Every family of device PlugHub knows about. [displayName] is plain-language, safe for the main UI. */
@Serializable
enum class Brand(val displayName: String) {
    TUYA("Smart Life / Tuya"),
    KASA("TP-Link Kasa"),
    TAPO("TP-Link Tapo"),
    SHELLY("Shelly"),
    TASMOTA("Tasmota"),
    ESPHOME("ESPHome"),
    SONOFF("Sonoff"),
    WEMO("Belkin WeMo"),
    GENERIC_HTTP("Custom web plug"),
    MATTER("Matter device"),
    DEMO("Demo plug"),
    UNKNOWN("Unknown device"),
}

/** Optional features. The UI shows a control only if the device's capability set contains it. */
@Serializable
enum class Capability {
    /** Basic on/off. Every controllable device has it. */
    POWER,
    /** Live watts (and maybe volts / amps). */
    METERING,
    /** More than one switchable outlet (power strips). */
    MULTI_OUTLET,
    /** Weekly schedules stored on the plug, which run with the phone off. */
    DEVICE_SCHEDULES,
    /** "Turn off in N minutes" timer stored on the plug. */
    DEVICE_COUNTDOWN,
    /** Status light on the plug can be switched off. */
    LED,
    /** The plug's own name can be changed. */
    RENAME_ON_DEVICE,
    /** The plug pushes state changes, so polling can be relaxed. */
    PUSH_UPDATES,
}

/** What still has to happen before a found device can be controlled. */
@Serializable
enum class Needs {
    NONE,
    /** Tuya: a local key has to be imported. */
    KEY,
    /** Kasa/Tapo (KLAP), Shelly, Tasmota with a password: a login is needed. */
    LOGIN,
    /** Matter: add through Google Home instead. */
    USE_GOOGLE_HOME,
    /** We found something but couldn't identify it. */
    IDENTIFY,
}
