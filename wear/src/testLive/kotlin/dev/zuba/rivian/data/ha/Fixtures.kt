package dev.zuba.rivian.data.ha

/** Sample Home Assistant responses. None of these are real readings or real identifiers. */
object Fixtures {

    /** The example from the build plan, verbatim. */
    val R2_EXAMPLE = """
        {
          "entity_id": "sensor.rivian_watch_snapshot",
          "state": "ok",
          "attributes": {
            "schema_version": 1,
            "vehicle_model": "R2",
            "rear_kind": "liftgate",
            "supported_actions": ["climate_start", "climate_stop", "lock", "unlock", "liftgate_open", "liftgate_close", "frunk_open"],
            "battery_pct": 76,
            "range_value": 218,
            "range_unit": "mi",
            "lock_state": "locked",
            "rear_state": "closed",
            "frunk_state": "open",
            "charge_state": "charging",
            "charge_limit_pct": 80,
            "charge_minutes_left": 42,
            "cabin_temp": 104,
            "target_temp": 72,
            "temp_unit": "°F",
            "preconditioning": false,
            "no_updates_since": null,
            "allowed_actions": ["climate_start"]
          }
        }
    """.trimIndent()

    val R2_STALE = R2_EXAMPLE.replace("\"state\": \"ok\"", "\"state\": \"stale\"")

    val R1T = """
        {
          "entity_id": "sensor.rivian_watch_snapshot",
          "state": "ok",
          "attributes": {
            "schema_version": 1,
            "vehicle_model": "R1T",
            "rear_kind": "tailgate",
            "supported_actions": ["climate_start", "climate_stop", "lock", "unlock", "tailgate_drop", "frunk_open"],
            "battery_pct": 54,
            "range_value": 301,
            "range_unit": "km",
            "lock_state": "locked",
            "rear_state": "closed",
            "frunk_state": "closed",
            "charge_state": "unplugged",
            "allowed_actions": []
          }
        }
    """.trimIndent()

    /**
     * The example package exactly as distributed, before any entity is mapped, as rendered by
     * `home-assistant/tools/check_package.py --print`.
     */
    const val RENDERED_UNTOUCHED_PACKAGE = """{"entity_id": "sensor.rivian_watch_snapshot", "state": "unknown", "attributes": {"schema_version": 1, "vehicle_name": null, "vehicle_model": null, "rear_kind": "none", "supported_actions": [], "allowed_actions": [], "battery_pct": null, "range_value": null, "range_unit": null, "lock_state": "unknown", "rear_state": null, "frunk_state": "unknown", "charge_state": "unknown", "charge_limit_pct": null, "charge_minutes_left": null, "charge_power_kw": null, "cabin_temp": null, "temp_unit": null, "target_temp": null, "preconditioning": null, "steering_heat": null, "driver_seat_heat": null, "alarm_sounding": null, "software_version": null, "wifi_status": null, "wifi_ssid": null, "wifi_dbm": null, "wifi_mhz": null, "wifi_mbps": null, "cell_carrier": null, "cell_mode": null, "cell_dbm": null, "tire_unit": null, "tire_front_left": null, "tire_front_right": null, "tire_rear_left": null, "tire_rear_right": null, "tire_front_left_status": null, "tire_front_right_status": null, "tire_rear_left_status": null, "tire_rear_right_status": null, "door_front_left": null, "door_front_right": null, "door_rear_left": null, "door_rear_right": null, "no_updates_since": null}}"""

    /** The same package mapped to a made-up R2, rendered the same way. */
    const val RENDERED_R2_PACKAGE = """{"entity_id": "sensor.rivian_watch_snapshot", "state": "ok", "attributes": {"schema_version": 1, "vehicle_name": "Juniper", "vehicle_model": "R2", "rear_kind": "liftgate", "supported_actions": ["climate_start", "climate_stop", "lock", "unlock", "liftgate_open", "liftgate_close", "frunk_open", "steering_heat_on", "steering_heat_off", "driver_seat_heat_on", "driver_seat_heat_off", "alarm_on", "alarm_off"], "allowed_actions": [], "battery_pct": 76.0, "range_value": 218.0, "range_unit": "mi", "lock_state": "locked", "rear_state": "closed", "frunk_state": "open", "charge_state": "charging", "charge_limit_pct": 80.0, "charge_minutes_left": 42.0, "charge_power_kw": 11.5, "cabin_temp": 104.0, "temp_unit": "°F", "target_temp": 72.0, "preconditioning": false, "steering_heat": false, "driver_seat_heat": "off", "alarm_sounding": false, "software_version": "2026.46.0", "wifi_status": "connected", "wifi_ssid": "Garage", "wifi_dbm": -58.0, "wifi_mhz": 5200.0, "wifi_mbps": 433.0, "cell_carrier": "Demo Mobile", "cell_mode": "LTE", "cell_dbm": -97.0, "tire_unit": "psi", "tire_front_left": 42.3, "tire_front_right": 42.0, "tire_rear_left": 43.1, "tire_rear_right": 42.8, "tire_front_left_status": "ok", "tire_front_right_status": "ok", "tire_rear_left_status": "warning_soft", "tire_rear_right_status": "ok", "door_front_left": "closed", "door_front_right": "closed", "door_rear_left": "closed", "door_rear_right": "open", "no_updates_since": null}}"""

    /** What Home Assistant answers when the entity does not exist. */
    const val ENTITY_NOT_FOUND = """{"message":"Entity not found."}"""

    /** A login page from something in front of Home Assistant. */
    const val PROXY_LOGIN_PAGE = "<!DOCTYPE html><html><head><title>Sign in</title></head><body>Access</body></html>"
}
