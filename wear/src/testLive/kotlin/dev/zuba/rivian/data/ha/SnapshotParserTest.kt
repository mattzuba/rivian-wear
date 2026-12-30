package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.domain.ChargeState
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.DistanceUnit
import dev.zuba.rivian.domain.DoorPosition
import dev.zuba.rivian.domain.HeatLevel
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.PressureUnit
import dev.zuba.rivian.domain.RearKind
import dev.zuba.rivian.domain.TempUnit
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireStatus
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleHealth
import dev.zuba.rivian.domain.WifiStatus
import org.json.JSONObject
import org.junit.Test

class SnapshotParserTest {

    private fun parse(attributes: String, state: String = "\"ok\"") =
        SnapshotParser.parse("""{"entity_id":"sensor.rivian_watch_snapshot","state":$state,"attributes":{$attributes}}""")!!

    @Test fun `the build plan's example R2 response parses field for field`() {
        val snapshot = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        assertThat(snapshot.schemaVersion).isEqualTo(1)
        assertThat(snapshot.schemaSupported).isTrue()
        assertThat(snapshot.health).isEqualTo(VehicleHealth.OK)
        assertThat(snapshot.vehicleModel).isEqualTo("R2")
        assertThat(snapshot.rearKind).isEqualTo(RearKind.LIFTGATE)
        assertThat(snapshot.supportedActions).containsExactly(
            VehicleAction.CLIMATE_START, VehicleAction.CLIMATE_STOP, VehicleAction.LOCK, VehicleAction.UNLOCK,
            VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE, VehicleAction.FRUNK_OPEN,
        )
        assertThat(snapshot.allowedActions).containsExactly(VehicleAction.CLIMATE_START)
        assertThat(snapshot.batteryPct).isEqualTo(76)
        assertThat(snapshot.rangeValue).isEqualTo(218)
        assertThat(snapshot.rangeUnit).isEqualTo(DistanceUnit.MILES)
        assertThat(snapshot.lockState).isEqualTo(LockState.LOCKED)
        assertThat(snapshot.rearState).isEqualTo(ClosureState.CLOSED)
        assertThat(snapshot.frunkState).isEqualTo(ClosureState.OPEN)
        assertThat(snapshot.chargeState).isEqualTo(ChargeState.CHARGING)
        assertThat(snapshot.chargeLimitPct).isEqualTo(80)
        assertThat(snapshot.chargeMinutesLeft).isEqualTo(42)
        assertThat(snapshot.cabinTemp).isEqualTo(104)
        assertThat(snapshot.targetTemp).isEqualTo(72)
        assertThat(snapshot.tempUnit).isEqualTo(TempUnit.FAHRENHEIT)
        assertThat(snapshot.preconditioning).isFalse()
    }

    @Test fun `the example package before mapping reads as nothing known and nothing offered`() {
        val snapshot = SnapshotParser.parse(Fixtures.RENDERED_UNTOUCHED_PACKAGE)!!
        assertThat(snapshot.health).isEqualTo(VehicleHealth.UNKNOWN)
        assertThat(snapshot.schemaSupported).isTrue()
        assertThat(snapshot.supportedActions).isEmpty()
        assertThat(snapshot.allowedActions).isEmpty()
        assertThat(snapshot.batteryPct).isNull()
        assertThat(snapshot.rangeValue).isNull()
        assertThat(snapshot.lockState).isEqualTo(LockState.UNKNOWN)
        assertThat(snapshot.frunkState).isEqualTo(ClosureState.UNKNOWN)
        assertThat(snapshot.chargeState).isEqualTo(ChargeState.UNKNOWN)
        assertThat(snapshot.rearKind).isEqualTo(RearKind.NONE)
        assertThat(snapshot.rearState).isNull()
        assertThat(snapshot.preconditioning).isNull()
        assertThat(snapshot.vehicleModel).isNull()
        assertThat(snapshot.vehicleName).isNull()
        assertThat(listOf(snapshot.chargePowerKw, snapshot.steeringHeat, snapshot.driverSeatHeat, snapshot.alarmSounding, snapshot.softwareVersion))
            .containsExactly(null, null, null, null, null)
        assertThat(snapshot.tireUnit).isNull()
        assertThat(snapshot.tirePressures).isEmpty()
        assertThat(snapshot.tireStatuses).isEmpty()
        assertThat(snapshot.doors).isEmpty()
    }

    @Test fun `the example package mapped to an R2 reads the same as the build plan's example`() {
        val rendered = SnapshotParser.parse(Fixtures.RENDERED_R2_PACKAGE)!!
        val planned = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        // The package allows nothing by default. Since the plan was written it also reports
        // the vehicle's name, charging power, heat, alarm, software version, connectivity, tires and
        // doors, and can list six more actions.
        val added = setOf(
            VehicleAction.STEERING_HEAT_ON, VehicleAction.STEERING_HEAT_OFF, VehicleAction.DRIVER_SEAT_HEAT_ON,
            VehicleAction.DRIVER_SEAT_HEAT_OFF, VehicleAction.ALARM_ON, VehicleAction.ALARM_OFF,
        )
        assertThat(rendered).isEqualTo(
            planned.copy(
                vehicleName = "Juniper",
                allowedActions = emptySet(),
                supportedActions = planned.supportedActions + added,
                chargePowerKw = 11.5,
                steeringHeat = false,
                driverSeatHeat = HeatLevel.OFF,
                alarmSounding = false,
                softwareVersion = "2026.46.0",
                wifiStatus = WifiStatus.CONNECTED,
                wifiSsid = "Garage",
                wifiDbm = -58,
                wifiMhz = 5200,
                wifiMbps = 433,
                cellCarrier = "Demo Mobile",
                cellMode = "LTE",
                cellDbm = -97,
                tireUnit = PressureUnit.PSI,
                tirePressures = mapOf(
                    TirePosition.FRONT_LEFT to 42.3, TirePosition.FRONT_RIGHT to 42.0,
                    TirePosition.REAR_LEFT to 43.1, TirePosition.REAR_RIGHT to 42.8,
                ),
                tireStatuses = TirePosition.entries.associateWith { TireStatus.OK } + (TirePosition.REAR_LEFT to TireStatus.WARNING_SOFT),
                doors = DoorPosition.entries.associateWith { ClosureState.CLOSED } + (DoorPosition.REAR_RIGHT to ClosureState.OPEN),
            ),
        )
    }

    @Test fun `zero stays zero and missing stays unknown`() {
        val snapshot = parse(""""schema_version":1,"battery_pct":0,"range_value":0,"range_unit":"mi"""")
        assertThat(snapshot.batteryPct).isEqualTo(0)
        assertThat(snapshot.rangeValue).isEqualTo(0)
        assertThat(snapshot.lockState).isNull()
        assertThat(snapshot.chargeState).isNull()
        assertThat(snapshot.frunkState).isNull()
        assertThat(snapshot.cabinTemp).isNull()
        assertThat(snapshot.preconditioning).isNull()
        assertThat(snapshot.chargeMinutesLeft).isNull()
    }

    @Test fun `unavailable readings never become a number`() {
        val snapshot = parse(
            """"schema_version":1,"battery_pct":"unavailable","range_value":null,"range_unit":"mi",
               "charge_limit_pct":"unknown","charge_minutes_left":"","cabin_temp":"None","temp_unit":"°F",
               "preconditioning":"off"""",
        )
        assertThat(snapshot.batteryPct).isNull()
        assertThat(snapshot.rangeValue).isNull()
        assertThat(snapshot.chargeLimitPct).isNull()
        assertThat(snapshot.chargeMinutesLeft).isNull()
        assertThat(snapshot.cabinTemp).isNull()
        // Only a real boolean counts. Text is never read as "stopped".
        assertThat(snapshot.preconditioning).isNull()
    }

    @Test fun `numbers written as text or with decimals are accepted, impossible ones are not`() {
        val snapshot = parse(""""schema_version":"1","battery_pct":"76.4","range_value":350.6,"range_unit":"km","charge_limit_pct":140""")
        assertThat(snapshot.schemaVersion).isEqualTo(1)
        assertThat(snapshot.batteryPct).isEqualTo(76)
        assertThat(snapshot.rangeValue).isEqualTo(351)
        assertThat(snapshot.rangeUnit).isEqualTo(DistanceUnit.KILOMETERS)
        assertThat(snapshot.chargeLimitPct).isNull()
        assertThat(parse(""""schema_version":1,"battery_pct":-3""").batteryPct).isNull()
    }

    @Test fun `metric units are kept and an unknown unit is never guessed`() {
        val metric = parse(""""schema_version":1,"range_value":350,"range_unit":"km","cabin_temp":21,"target_temp":20,"temp_unit":"°C"""")
        assertThat(metric.rangeUnit).isEqualTo(DistanceUnit.KILOMETERS)
        assertThat(metric.tempUnit).isEqualTo(TempUnit.CELSIUS)
        assertThat(metric.cabinTemp).isEqualTo(21)

        val unknown = parse(""""schema_version":1,"range_value":350,"range_unit":"furlongs","cabin_temp":21,"temp_unit":"K"""")
        assertThat(unknown.rangeUnit).isNull()
        assertThat(unknown.tempUnit).isNull()
        assertThat(unknown.cabinTemp).isNull()
    }

    @Test fun `unexpected enum values become unknown, not a neighbouring state`() {
        val snapshot = parse(
            """"schema_version":1,"rear_kind":"liftgate","lock_state":"ajar","rear_state":"wobbling",
               "frunk_state":"OPEN","charge_state":"charging_active"""",
        )
        assertThat(snapshot.lockState).isEqualTo(LockState.UNKNOWN)
        assertThat(snapshot.rearState).isEqualTo(ClosureState.UNKNOWN)
        assertThat(snapshot.frunkState).isEqualTo(ClosureState.UNKNOWN)
        assertThat(snapshot.chargeState).isEqualTo(ChargeState.UNKNOWN)
    }

    @Test fun `every documented lock, closure and charge value is understood`() {
        val locks = listOf("locked", "unlocked", "locking", "unlocking", "jammed", "unknown")
        assertThat(locks.map { parse(""""lock_state":"$it"""").lockState }).containsExactlyElementsIn(LockState.entries).inOrder()
        val closures = listOf("open", "closed", "opening", "closing", "unknown", "unavailable")
        assertThat(closures.map { parse(""""frunk_state":"$it"""").frunkState }).containsExactlyElementsIn(ClosureState.entries).inOrder()
        val charges = listOf("unplugged", "plugged_idle", "charging", "complete", "fault", "unknown")
        assertThat(charges.map { parse(""""charge_state":"$it"""").chargeState }).containsExactlyElementsIn(ChargeState.entries).inOrder()
    }

    @Test fun `sensor state maps to health, and Home Assistant's own unknown and unavailable are handled`() {
        assertThat(parse("", "\"ok\"").health).isEqualTo(VehicleHealth.OK)
        assertThat(parse("", "\"stale\"").health).isEqualTo(VehicleHealth.STALE)
        for (state in listOf("\"unknown\"", "\"unavailable\"", "\"OK\"", "\"\"", "null", "7")) {
            assertThat(parse("", state).health).isEqualTo(VehicleHealth.UNKNOWN)
        }
    }

    @Test fun `a missing, malformed or different schema version is unsupported`() {
        assertThat(parse("").schemaSupported).isFalse()
        assertThat(parse(""""schema_version":"one"""").schemaSupported).isFalse()
        assertThat(parse(""""schema_version":1.5""").schemaSupported).isFalse()
        assertThat(parse(""""schema_version":2""").schemaSupported).isFalse()
        assertThat(parse(""""schema_version":2""").schemaVersion).isEqualTo(2)
        assertThat(parse(""""schema_version":1""").schemaSupported).isTrue()
    }

    @Test fun `absent capability lists grant nothing`() {
        val snapshot = parse(""""schema_version":1,"rear_kind":"liftgate","lock_state":"unlocked"""")
        assertThat(snapshot.supportedActions).isEmpty()
        assertThat(snapshot.allowedActions).isEmpty()
        // A list of the wrong type grants nothing either.
        assertThat(parse(""""supported_actions":"lock","allowed_actions":{"lock":true}""").supportedActions).isEmpty()
    }

    @Test fun `unknown commands and frunk close are ignored wherever they appear`() {
        val snapshot = parse(
            """"schema_version":1,"rear_kind":"liftgate",
               "supported_actions":["lock","frunk_open","frunk_close","tailgate_close","toggle","honk",7,null],
               "allowed_actions":["frunk_close","lock","toggle"]""",
        )
        assertThat(snapshot.supportedActions).containsExactly(VehicleAction.LOCK, VehicleAction.FRUNK_OPEN)
        assertThat(snapshot.allowedActions).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `an action is never allowed unless it is also supported`() {
        val snapshot = parse(""""schema_version":1,"supported_actions":["lock"],"allowed_actions":["lock","unlock","climate_start"]""")
        assertThat(snapshot.allowedActions).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `an R1T offers only drop tailgate at the rear`() {
        val snapshot = SnapshotParser.parse(Fixtures.R1T)!!
        assertThat(snapshot.rearKind).isEqualTo(RearKind.TAILGATE)
        assertThat(snapshot.supportedActions).contains(VehicleAction.TAILGATE_DROP)
        assertThat(snapshot.supportedActions).containsNoneOf(VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE)
        assertThat(snapshot.rearState).isEqualTo(ClosureState.CLOSED)
    }

    @Test fun `rear actions for the wrong mechanism are dropped`() {
        val tailgate = parse(""""schema_version":1,"rear_kind":"tailgate","supported_actions":["liftgate_open","liftgate_close","lock"]""")
        assertThat(tailgate.supportedActions).containsExactly(VehicleAction.LOCK)
        val liftgate = parse(""""schema_version":1,"rear_kind":"liftgate","supported_actions":["tailgate_drop","lock"]""")
        assertThat(liftgate.supportedActions).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `conflicting rear mappings remove every rear action but leave the rest`() {
        for (kind in listOf("liftgate", "tailgate")) {
            val snapshot = parse(
                """"schema_version":1,"rear_kind":"$kind",
                   "supported_actions":["liftgate_open","liftgate_close","tailgate_drop","lock","frunk_open"],
                   "allowed_actions":["liftgate_open","tailgate_drop","lock"]""",
            )
            assertThat(snapshot.supportedActions).containsExactly(VehicleAction.LOCK, VehicleAction.FRUNK_OPEN)
            assertThat(snapshot.allowedActions).containsExactly(VehicleAction.LOCK)
        }
    }

    @Test fun `no mapped rear means no rear state and no rear command`() {
        for (kind in listOf("\"none\"", "\"hatch\"", "null", "3")) {
            val snapshot = parse(""""schema_version":1,"rear_kind":$kind,"rear_state":"closed","supported_actions":["liftgate_open","tailgate_drop","lock"]""")
            assertThat(snapshot.rearKind).isEqualTo(RearKind.NONE)
            assertThat(snapshot.rearState).isNull()
            assertThat(snapshot.supportedActions).containsExactly(VehicleAction.LOCK)
        }
    }

    @Test fun `anything that is not an entity state object is rejected whole`() {
        assertThat(SnapshotParser.parse("")).isNull()
        assertThat(SnapshotParser.parse("<html><body>Sign in</body></html>")).isNull()
        assertThat(SnapshotParser.parse("[1,2,3]")).isNull()
        assertThat(SnapshotParser.parse("""{"message":"Entity not found."}""")).isNull()
        assertThat(SnapshotParser.parse("""{"state":"ok","attributes":""")).isNull()
    }

    @Test fun `a state with no attributes object is readable but offers nothing`() {
        val snapshot = SnapshotParser.parse("""{"state":"unavailable","attributes":"oops"}""")!!
        assertThat(snapshot.health).isEqualTo(VehicleHealth.UNKNOWN)
        assertThat(snapshot.schemaSupported).isFalse()
        assertThat(snapshot.supportedActions).isEmpty()
    }

    @Test fun `charging power, heat, alarm and software version are read exactly or not at all`() {
        val full = parse(""""charge_power_kw":11.5,"steering_heat":true,"driver_seat_heat":"medium","alarm_sounding":false,"software_version":"2026.46.0"""")
        assertThat(full.chargePowerKw).isEqualTo(11.5)
        assertThat(full.steeringHeat).isTrue()
        assertThat(full.driverSeatHeat).isEqualTo(HeatLevel.MEDIUM)
        assertThat(full.alarmSounding).isFalse()
        assertThat(full.softwareVersion).isEqualTo("2026.46.0")
        assertThat(SnapshotParser.parse(SnapshotParser.encode(full))).isEqualTo(full)

        val levels = listOf("off", "low", "medium", "high")
        assertThat(levels.map { parse(""""driver_seat_heat":"$it"""").driverSeatHeat }).containsExactlyElementsIn(HeatLevel.entries).inOrder()
        assertThat(parse(""""charge_power_kw":0""").chargePowerKw).isEqualTo(0.0)
        assertThat(parse(""""charge_power_kw":"7.2"""").chargePowerKw).isEqualTo(7.2)

        // Anything else is "not reported": never off, never on, never zero.
        val odd = parse(""""charge_power_kw":"unavailable","steering_heat":"on","driver_seat_heat":"level_3","alarm_sounding":"off","software_version":2026""")
        assertThat(odd.chargePowerKw).isNull()
        assertThat(odd.steeringHeat).isNull()
        assertThat(odd.driverSeatHeat).isNull()
        assertThat(odd.alarmSounding).isNull()
        assertThat(odd.softwareVersion).isNull()
        for (bad in listOf("-1", "1001", "null", "true")) assertThat(parse(""""charge_power_kw":$bad""").chargePowerKw).isNull()
        for (bad in listOf("1", "0", "null", "\"true\"")) {
            assertThat(parse(""""steering_heat":$bad""").steeringHeat).isNull()
            assertThat(parse(""""alarm_sounding":$bad""").alarmSounding).isNull()
        }
        assertThat(parse(""""software_version":"${"9".repeat(60)}"""").softwareVersion).hasLength(24)
        val absent = parse("")
        assertThat(listOf(absent.chargePowerKw, absent.steeringHeat, absent.driverSeatHeat, absent.alarmSounding, absent.softwareVersion))
            .containsExactly(null, null, null, null, null)
    }

    @Test fun `connectivity is read exactly or not at all`() {
        val full = parse(
            """"wifi_status":"connected","wifi_ssid":"Garage","wifi_dbm":-58.0,"wifi_mhz":5200.0,"wifi_mbps":433,""" +
                """"cell_carrier":"Demo Mobile","cell_mode":"LTE","cell_dbm":"-97"""",
        )
        assertThat(full.wifiStatus).isEqualTo(WifiStatus.CONNECTED)
        assertThat(full.wifiSsid).isEqualTo("Garage")
        assertThat(full.wifiDbm).isEqualTo(-58)
        assertThat(full.wifiMhz).isEqualTo(5200)
        assertThat(full.wifiMbps).isEqualTo(433)
        assertThat(full.cellCarrier).isEqualTo("Demo Mobile")
        assertThat(full.cellMode).isEqualTo("LTE")
        assertThat(full.cellDbm).isEqualTo(-97)
        assertThat(SnapshotParser.parse(SnapshotParser.encode(full))).isEqualTo(full)

        // Every status the integration can report, by its own name.
        assertThat(WifiStatus.entries.map { parse(""""wifi_status":"${it.wire}"""").wifiStatus }).containsExactlyElementsIn(WifiStatus.entries).inOrder()
        assertThat(parse(""""wifi_mhz":2412,"wifi_mbps":1""").let { it.wifiMhz to it.wifiMbps }).isEqualTo(2412 to 1)
        // A network named only with digits arrives from Home Assistant as a number.
        assertThat(parse(""""wifi_ssid":5551234""").wifiSsid).isEqualTo("5551234")

        // Anything else is "not reported": never connected, never a made-up number.
        for (bad in listOf("\"Connected\"", "\"on\"", "\"unavailable\"", "true", "1", "null")) {
            assertThat(parse(""""wifi_status":$bad""").wifiStatus).isNull()
        }
        // A frequency in GHz, a band number or zero is not a frequency in MHz.
        for (bad in listOf("5.2", "5", "0", "999", "8001", "-5200", "\"unknown\"", "null", "true")) {
            assertThat(parse(""""wifi_mhz":$bad""").wifiMhz).isNull()
        }
        for (bad in listOf("0", "-1", "86.7", "100001", "\"fast\"", "null", "true")) {
            assertThat(parse(""""wifi_mbps":$bad""").wifiMbps).isNull()
        }
        for (bad in listOf("0", "12", "-255", "\"unknown\"", "null")) {
            assertThat(parse(""""wifi_dbm":$bad""").wifiDbm).isNull()
            assertThat(parse(""""cell_dbm":$bad""").cellDbm).isNull()
        }
        for (bad in listOf("\"\"", "\"   \"", "null", "true", "1.5", "[\"a\"]")) {
            assertThat(parse(""""wifi_ssid":$bad""").wifiSsid).isNull()
            assertThat(parse(""""cell_carrier":$bad""").cellCarrier).isNull()
            assertThat(parse(""""cell_mode":$bad""").cellMode).isNull()
        }
        assertThat(parse(""""wifi_ssid":"${"n".repeat(60)}"""").wifiSsid).hasLength(32)
        assertThat(parse(""""cell_carrier":"${"c".repeat(60)}"""").cellCarrier).hasLength(24)

        // A package from before these fields existed: nothing reported, nothing invented.
        val absent = parse(""""schema_version":1,"battery_pct":76""")
        assertThat(listOf(absent.wifiStatus, absent.wifiSsid, absent.wifiDbm, absent.wifiMhz, absent.wifiMbps, absent.cellCarrier, absent.cellMode, absent.cellDbm))
            .containsExactly(null, null, null, null, null, null, null, null)
        assertThat(absent.batteryPct).isEqualTo(76)
    }

    @Test fun `connectivity fields grant nothing and change no other reading`() {
        val plain = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        val withLinks = SnapshotParser.parse(
            Fixtures.R2_EXAMPLE.replace("\"schema_version\": 1,", "\"schema_version\": 1, \"wifi_status\": \"connected\", \"cell_dbm\": -85,"),
        )!!
        assertThat(withLinks.wifiStatus).isEqualTo(WifiStatus.CONNECTED)
        assertThat(withLinks.copy(wifiStatus = null, cellDbm = null)).isEqualTo(plain)
        assertThat(withLinks.allowedActions).isEqualTo(plain.allowedActions)
        assertThat(withLinks.supportedActions).isEqualTo(plain.supportedActions)
    }

    @Test fun `tires are read exactly or not at all`() {
        val full = parse(
            """"tire_unit":"psi","tire_front_left":42.3,"tire_front_right":"42","tire_rear_left":0,"tire_rear_right":87.1,""" +
                """"tire_front_left_status":"ok","tire_front_right_status":"warning_soft",""" +
                """"tire_rear_left_status":"warning_puncture","tire_rear_right_status":"warning_hard"""",
        )
        assertThat(full.tireUnit).isEqualTo(PressureUnit.PSI)
        // Zero is a reading: it can be a flat tire.
        assertThat(full.tirePressures).containsExactly(
            TirePosition.FRONT_LEFT, 42.3, TirePosition.FRONT_RIGHT, 42.0, TirePosition.REAR_LEFT, 0.0, TirePosition.REAR_RIGHT, 87.1,
        )
        assertThat(full.tireStatuses).containsExactly(
            TirePosition.FRONT_LEFT, TireStatus.OK, TirePosition.FRONT_RIGHT, TireStatus.WARNING_SOFT,
            TirePosition.REAR_LEFT, TireStatus.WARNING_PUNCTURE, TirePosition.REAR_RIGHT, TireStatus.WARNING_HARD,
        )
        assertThat(SnapshotParser.parse(SnapshotParser.encode(full))).isEqualTo(full)

        // Each unit with its own limits, 0 and 6 bar.
        for ((unit, inside, outside) in listOf(Triple("psi", 87.1, 87.2), Triple("bar", 6.0, 6.01), Triple("kPa", 600.0, 600.5))) {
            val read = parse(""""tire_unit":"$unit","tire_front_left":$inside,"tire_front_right":$outside,"tire_rear_left":-0.1""")
            assertWithMessage(unit).that(read.tireUnit!!.label).isEqualTo(unit)
            assertWithMessage(unit).that(read.tirePressures).containsExactly(TirePosition.FRONT_LEFT, inside)
            assertWithMessage(unit).that(SnapshotParser.parse(SnapshotParser.encode(read))).isEqualTo(read)
        }

        // Without a unit the app knows, a figure could be anything.
        for (unit in listOf("null", "\"\"", "\"PSI\"", "\"kpa\"", "\"mmHg\"", "7", "true")) {
            val read = parse(""""tire_unit":$unit,"tire_front_left":42,"tire_front_left_status":"ok"""")
            assertWithMessage(unit).that(read.tireUnit).isNull()
            assertWithMessage(unit).that(read.tirePressures).isEmpty()
            // The vehicle's verdict does not need one.
            assertWithMessage(unit).that(read.tireStatuses).containsExactly(TirePosition.FRONT_LEFT, TireStatus.OK)
        }
        assertThat(parse(""""tire_front_left":42""").tirePressures).isEmpty()
        for (bad in listOf("null", "\"unknown\"", "\"unavailable\"", "\"\"", "true", "[42]", "{}", "\"NaN\"", "\"Infinity\"")) {
            assertWithMessage(bad).that(parse(""""tire_unit":"psi","tire_front_left":$bad""").tirePressures).isEmpty()
        }
        // An unheard-of status is not reported: never OK, and never a warning.
        for (bad in listOf("null", "\"OK\"", "\"low\"", "\"warning\"", "\"unknown\"", "\"unavailable\"", "true", "1")) {
            assertWithMessage(bad).that(parse(""""tire_front_left_status":$bad""").tireStatuses).isEmpty()
        }

        // A package from before these fields existed.
        val absent = parse(""""schema_version":1,"battery_pct":76""")
        assertThat(absent.tireUnit).isNull()
        assertThat(absent.tirePressures).isEmpty()
        assertThat(absent.tireStatuses).isEmpty()
    }

    @Test fun `tire fields grant nothing and change no other reading`() {
        val plain = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        val withTires = SnapshotParser.parse(
            Fixtures.R2_EXAMPLE.replace(
                "\"schema_version\": 1,",
                "\"schema_version\": 1, \"tire_unit\": \"bar\", \"tire_rear_left\": 2.1, \"tire_rear_left_status\": \"warning_puncture\",",
            ),
        )!!
        assertThat(withTires.tireStatuses).containsExactly(TirePosition.REAR_LEFT, TireStatus.WARNING_PUNCTURE)
        assertThat(withTires.copy(tireUnit = null, tirePressures = emptyMap(), tireStatuses = emptyMap())).isEqualTo(plain)
        assertThat(withTires.allowedActions).isEqualTo(plain.allowedActions)
        assertThat(withTires.supportedActions).isEqualTo(plain.supportedActions)
    }

    @Test fun `a door is open, closed or not reported`() {
        val full = parse(""""door_front_left":"open","door_front_right":"closed","door_rear_left":"closed","door_rear_right":"open"""")
        assertThat(full.doors).containsExactly(
            DoorPosition.FRONT_LEFT, ClosureState.OPEN, DoorPosition.FRONT_RIGHT, ClosureState.CLOSED,
            DoorPosition.REAR_LEFT, ClosureState.CLOSED, DoorPosition.REAR_RIGHT, ClosureState.OPEN,
        )
        assertThat(SnapshotParser.parse(SnapshotParser.encode(full))).isEqualTo(full)

        // Each field is its own door's.
        for (position in DoorPosition.entries) {
            val one = parse(""""door_${position.wire}":"open"""")
            assertWithMessage(position.name).that(one.doors).containsExactly(position, ClosureState.OPEN)
            assertWithMessage(position.name).that(SnapshotParser.parse(SnapshotParser.encode(one))).isEqualTo(one)
        }

        // Never taken as closed, and never as anything a door cannot be.
        for (bad in listOf(
            "null", "\"\"", "\"on\"", "\"off\"", "\"OPEN\"", "\"Closed\"", "\"opening\"", "\"closing\"", "\"ajar\"", "\"unknown\"", "\"unavailable\"",
            "true", "false", "0", "1", "[\"open\"]", "{}",
        )) {
            assertWithMessage(bad).that(parse(""""door_front_left":$bad,"door_rear_left":"closed"""").doors).containsExactly(DoorPosition.REAR_LEFT, ClosureState.CLOSED)
        }

        // A package from before these fields existed.
        assertThat(parse(""""schema_version":1,"battery_pct":76""").doors).isEmpty()
    }

    @Test fun `door fields grant nothing and change no other reading`() {
        val plain = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        val withDoors = SnapshotParser.parse(
            Fixtures.R2_EXAMPLE.replace("\"schema_version\": 1,", "\"schema_version\": 1, \"door_front_left\": \"open\", \"door_rear_right\": \"closed\","),
        )!!
        assertThat(withDoors.doors).containsExactly(DoorPosition.FRONT_LEFT, ClosureState.OPEN, DoorPosition.REAR_RIGHT, ClosureState.CLOSED)
        assertThat(withDoors.copy(doors = emptyMap())).isEqualTo(plain)
        assertThat(withDoors.allowedActions).isEqualTo(plain.allowedActions)
        assertThat(withDoors.supportedActions).isEqualTo(plain.supportedActions)
    }

    @Test fun `the vehicle's name is one printable line of at most 32, or not reported`() {
        fun name(json: String) = parse(""""vehicle_name":$json""").vehicleName
        assertThat(name("\"Juniper\"")).isEqualTo("Juniper")
        assertThat(name("\"  Pack Mule \"")).isEqualTo("Pack Mule")
        // A name of only digits arrives from Home Assistant as a number.
        assertThat(name("5551234")).isEqualTo("5551234")
        for (missing in listOf("null", "\"\"", "\"   \"", "\"\\n\\t\"", "true", "1.5", "[\"a\"]", "{}")) {
            assertWithMessage(missing).that(name(missing)).isNull()
        }
        // An older package, or an older app's cached reading, has no such field.
        assertThat(parse(""""schema_version":1,"battery_pct":76""").vehicleName).isNull()

        assertThat(name("\"Pack\\r\\nMule\\u0000\\u2028Two\\u0007\"")).isEqualTo("Pack Mule Two")
        assertThat(name("\"${"x".repeat(60)}\"")).isEqualTo("x".repeat(32))
        // The cap falls in the middle of the emoji: it goes whole, and so does the space before it.
        assertThat(name("\"${"x".repeat(31)}\uD83D\uDE99 y\"")).isEqualTo("x".repeat(31))
        assertThat(name("\"${"x".repeat(30)} \uD83D\uDE99\"")).isEqualTo("x".repeat(30))
        assertThat(name("\"${"x".repeat(30)}\uD83D\uDE99 y\"")).isEqualTo("x".repeat(30) + "\uD83D\uDE99")
    }

    @Test fun `the vehicle's name survives the cache unchanged`() {
        for (name in listOf("Juniper", "5551234", "x".repeat(31) + "\uD83D\uDE99", "\uD83D\uDE99".repeat(20), "Pack\nMule", "\"quoted\" \\ name")) {
            val snapshot = SnapshotParser.parse(
                JSONObject().put("state", "ok").put("attributes", JSONObject().put("vehicle_name", name)).toString(),
            )!!
            assertWithMessage(name).that(snapshot.vehicleName).isNotNull()
            assertWithMessage(name).that(SnapshotParser.parse(SnapshotParser.encode(snapshot))).isEqualTo(snapshot)
        }
    }

    @Test fun `the vehicle's name grants nothing and changes no other reading`() {
        val plain = SnapshotParser.parse(Fixtures.R2_EXAMPLE)!!
        // Even a name that is also an action's.
        val named = SnapshotParser.parse(Fixtures.R2_EXAMPLE.replace("\"schema_version\": 1,", "\"schema_version\": 1, \"vehicle_name\": \"unlock\","))!!
        assertThat(named).isEqualTo(plain.copy(vehicleName = "unlock"))
    }

    @Test fun `the cached form round-trips and carries nothing beyond the known fields`() {
        val withExtras = Fixtures.R2_EXAMPLE.replace(
            "\"schema_version\": 1,",
            "\"schema_version\": 1, \"vin\": \"SECRETVIN123\", \"latitude\": 33.4, \"friendly_name\": \"Private Name\",",
        )
        val snapshot = SnapshotParser.parse(withExtras)!!
        val cached = SnapshotParser.encode(snapshot)
        assertThat(SnapshotParser.parse(cached)).isEqualTo(snapshot)
        assertThat(cached).doesNotContain("SECRETVIN123")
        assertThat(cached).doesNotContain("latitude")
        assertThat(cached).doesNotContain("Private Name")
        assertThat(cached).doesNotContain("entity_id")
    }

    @Test fun `an empty snapshot round-trips without inventing values`() {
        val snapshot = parse("", "\"unknown\"")
        assertThat(SnapshotParser.parse(SnapshotParser.encode(snapshot))).isEqualTo(snapshot)
    }
}
