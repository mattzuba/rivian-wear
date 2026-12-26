package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.testing.r2
import dev.zuba.rivian.testing.r2Comfort
import java.time.Duration
import java.time.ZoneOffset
import org.junit.Test

class ViewStateReducerTest {

    private fun fresh(snapshot: VehicleSnapshot?, issue: ReadIssue? = null, age: Duration = Duration.ZERO) =
        VehicleData(SetupState.CONFIGURED, snapshot, NOW.minus(age), issue)

    private fun reduce(data: VehicleData, command: CommandStatus = CommandStatus.Idle, secure: Boolean = true) =
        ViewStateReducer.reduce(data, command, NOW, secure, UTC_FORMATTER)

    @Test fun `headline shows charge and range with units`() {
        val state = reduce(fresh(r2()))
        assertThat(state.headline).isEqualTo("76% · 218 mi")
        assertThat(state.status).isEqualTo(StatusLine("Locked · Charging"))
        assertThat(state.lastReadText).isEqualTo("4:12 PM")
        assertThat(state.needsSetup).isFalse()
    }

    @Test fun `battery ring fraction for 0, 50, 80, 100 and unknown are all distinct`() {
        fun ring(pct: Int?) = reduce(fresh(r2().copy(batteryPct = pct))).ringFraction
        assertThat(ring(0)).isEqualTo(0f)
        assertThat(ring(50)).isEqualTo(0.5f)
        assertThat(ring(80)).isEqualTo(0.8f)
        assertThat(ring(100)).isEqualTo(1f)
        assertThat(ring(null)).isNull()

        assertThat(ringSweepDegrees(0f)).isEqualTo(0f)
        assertThat(ringSweepDegrees(0.5f)).isEqualTo(180f)
        assertThat(ringSweepDegrees(0.8f)).isEqualTo(288f)
        assertThat(ringSweepDegrees(1f)).isEqualTo(360f)
        assertThat(ringSweepDegrees(null)).isNull()
    }

    @Test fun `the ring is never scaled to the charge limit`() {
        // 80% with an 80% limit is four fifths of the circle, not a full ring.
        val state = reduce(fresh(r2().copy(batteryPct = 80, chargeLimitPct = 80)))
        assertThat(state.ringFraction).isEqualTo(0.8f)
    }

    @Test fun `zero stays zero and missing stays unknown`() {
        assertThat(reduce(fresh(r2().copy(batteryPct = 0, rangeValue = 0))).headline).isEqualTo("0% · 0 mi")
        val missing = reduce(fresh(r2().copy(batteryPct = null)))
        assertThat(missing.headline).isEqualTo("— · 218 mi")
        assertThat(missing.contentDescription).contains("Battery unknown")
    }

    @Test fun `out of range charge is treated as unknown, not clamped`() {
        assertThat(reduce(fresh(r2().copy(batteryPct = 140))).ringFraction).isNull()
        assertThat(reduce(fresh(r2().copy(batteryPct = -3))).headline).startsWith("—")
    }

    @Test fun `metric units are shown as reported and range without a unit is not shown`() {
        val metric = r2().copy(rangeValue = 351, rangeUnit = DistanceUnit.KILOMETERS, cabinTemp = 40, targetTemp = 22, tempUnit = TempUnit.CELSIUS)
        val state = reduce(fresh(metric))
        assertThat(state.headline).isEqualTo("76% · 351 km")
        assertThat(state.details).contains(DetailRow("Cabin", "40°C"))
        assertThat(reduce(fresh(r2().copy(rangeUnit = null))).headline).isEqualTo("76%")
    }

    @Test fun `a missing optional sensor does not suppress unrelated data`() {
        val partial = r2().copy(rangeValue = null, cabinTemp = null, chargeState = null, frunkState = null, supportedActions = setOf(VehicleAction.LOCK, VehicleAction.UNLOCK), allowedActions = setOf(VehicleAction.UNLOCK))
        val state = reduce(fresh(partial))
        assertThat(state.headline).isEqualTo("76%")
        assertThat(state.status.text).isEqualTo("Locked")
        assertThat(state.controls.map { it.id }).containsExactly(ControlId.CLIMATE, ControlId.LOCK, ControlId.REAR).inOrder()
        assertThat(state.details.map { it.label }).doesNotContain("Cabin")
    }

    @Test fun `plugged in but idle is distinguished from charging`() {
        assertThat(reduce(fresh(r2().copy(chargeState = ChargeState.PLUGGED_IDLE))).status.text).isEqualTo("Locked · Plugged in")
        assertThat(reduce(fresh(r2().copy(chargeState = ChargeState.CHARGING))).status.text).isEqualTo("Locked · Charging")
        assertThat(reduce(fresh(r2().copy(chargeState = ChargeState.UNPLUGGED))).status.text).isEqualTo("Locked")
    }

    @Test fun `a known fault is a warning`() {
        val state = reduce(fresh(r2().copy(chargeState = ChargeState.FAULT)))
        assertThat(state.status).isEqualTo(StatusLine("Locked · Charge fault", warning = true))
    }

    @Test fun `the charger row says one short thing per state`() {
        fun charger(state: ChargeState?) = reduce(fresh(r2().copy(chargeState = state))).details.firstOrNull { it.label == "Charger" }?.value
        assertThat(charger(ChargeState.UNPLUGGED)).isEqualTo("Unplugged")
        // Kept shorter than "Charging complete", which fits one line. A longer value wrapped on a round screen.
        assertThat(charger(ChargeState.PLUGGED_IDLE)).isEqualTo("Plugged in, idle")
        assertThat(charger(ChargeState.CHARGING)).isEqualTo("Charging")
        assertThat(charger(ChargeState.COMPLETE)).isEqualTo("Charging complete")
        assertThat(charger(ChargeState.FAULT)).isEqualTo("Fault")
        assertThat(charger(ChargeState.UNKNOWN)).isNull()
        assertThat(charger(null)).isNull()
    }

    @Test fun `time left is shown only while charging and only when valid`() {
        fun rows(s: VehicleSnapshot) = reduce(fresh(s)).details.map { it.label }
        assertThat(rows(r2())).contains("Time left")
        assertThat(rows(r2().copy(chargeState = ChargeState.PLUGGED_IDLE))).doesNotContain("Time left")
        assertThat(rows(r2().copy(chargeMinutesLeft = 0))).doesNotContain("Time left")
        assertThat(reduce(fresh(r2().copy(chargeMinutesLeft = 95))).details).contains(DetailRow("Time left", "1 h 35 min"))
    }

    @Test fun `charging speed is shown in the status and in details, only while charging`() {
        fun state(kw: Double?, charge: ChargeState = ChargeState.CHARGING) = reduce(fresh(r2().copy(chargePowerKw = kw, chargeState = charge)))
        assertThat(state(11.5).status).isEqualTo(StatusLine("Locked • Charging 11.5 kW"))
        assertThat(state(11.5).details).contains(DetailRow("Charging speed", "11.5 kW"))
        assertThat(state(48.0).status.text).isEqualTo("Locked • Charging 48 kW")
        assertThat(state(7.24).status.text).isEqualTo("Locked • Charging 7.2 kW")
        assertThat(state(187.4).status.text).isEqualTo("Locked • Charging 187 kW")
        // Nothing flowing yet, or not reported: plain "Charging", never "0 kW".
        for (kw in listOf(null, 0.0, 0.04)) {
            assertThat(state(kw).status.text).isEqualTo("Locked · Charging")
            assertThat(state(kw).details.map { it.label }).doesNotContain("Charging speed")
        }
        // With no lock state the charging part stands alone.
        assertThat(reduce(fresh(r2(lock = null).copy(chargePowerKw = 11.5))).status.text).isEqualTo("Charging 11.5 kW")
        // A leftover number while not charging is not shown.
        for (charge in listOf(ChargeState.PLUGGED_IDLE, ChargeState.COMPLETE, ChargeState.UNPLUGGED, ChargeState.FAULT)) {
            assertThat(state(11.5, charge).status.text).doesNotContain("kW")
            assertThat(state(11.5, charge).details.map { it.label }).doesNotContain("Charging speed")
        }
    }

    private fun linked(s: VehicleSnapshot = r2()) = s.copy(
        wifiStatus = WifiStatus.CONNECTED, wifiSsid = "Garage", wifiDbm = -58, wifiMhz = 5200, wifiMbps = 433,
        cellCarrier = "Demo Mobile", cellMode = "LTE", cellDbm = -97,
    )

    private fun connectivityOf(s: VehicleSnapshot) = reduce(fresh(s)).connectivity

    @Test fun `connectivity lists what the vehicle reported, and its summary names the links in use`() {
        val connectivity = connectivityOf(linked())!!
        assertThat(connectivity.summary).isEqualTo("Wi-Fi · Cellular")
        assertThat(connectivity.wifi).containsExactly(
            DetailRow("Status", "Connected"), DetailRow("Network", "Garage"), DetailRow("Signal", "Good · -58 dBm"),
            DetailRow("Band", "5 GHz"), DetailRow("Link speed", "433 Mbps"),
        ).inOrder()
        assertThat(connectivity.cellular).containsExactly(
            DetailRow("Carrier", "Demo Mobile"), DetailRow("Network type", "LTE"), DetailRow("Signal", "Fair · -97 dBm"),
        ).inOrder()
    }

    @Test fun `with nothing reported there is no connectivity at all`() {
        // An older Home Assistant package, or none of the optional sensors enabled.
        assertThat(connectivityOf(r2())).isNull()
        assertThat(reduce(fresh(null, ReadIssue.MISSING_PACKAGE)).connectivity).isNull()
        assertThat(reduce(VehicleData()).connectivity).isNull()
        // Blank names and out-of-range numbers are not readings.
        assertThat(connectivityOf(r2().copy(wifiSsid = " ", cellCarrier = "", wifiDbm = 0, cellDbm = 40, wifiMhz = 900, wifiMbps = 0))).isNull()
    }

    @Test fun `signal strength is a word and the number, by the common zones`() {
        fun wifi(dbm: Int) = connectivityOf(r2().copy(wifiDbm = dbm))!!.wifi.single().value
        fun cell(dbm: Int) = connectivityOf(r2().copy(cellDbm = dbm))!!.cellular.single().value
        // Each boundary, and the value just weaker than it.
        assertThat(listOf(-30, -50, -51, -60, -61, -70, -71, -95).map(::wifi)).containsExactly(
            "Excellent · -30 dBm", "Excellent · -50 dBm", "Good · -51 dBm", "Good · -60 dBm",
            "Fair · -61 dBm", "Fair · -70 dBm", "Poor · -71 dBm", "Poor · -95 dBm",
        ).inOrder()
        assertThat(listOf(-65, -80, -81, -90, -91, -100, -101, -125).map(::cell)).containsExactly(
            "Excellent · -65 dBm", "Excellent · -80 dBm", "Good · -81 dBm", "Good · -90 dBm",
            "Fair · -91 dBm", "Fair · -100 dBm", "Poor · -101 dBm", "Poor · -125 dBm",
        ).inOrder()
        // The same number is judged differently on each link.
        assertThat(wifi(-85)).startsWith("Poor")
        assertThat(cell(-85)).startsWith("Good")
    }

    @Test fun `the Wi-Fi band is named from the channel frequency`() {
        fun band(mhz: Int) = connectivityOf(r2().copy(wifiMhz = mhz))?.wifi?.single()
        for (mhz in listOf(2412, 2437, 2484)) assertThat(band(mhz)).isEqualTo(DetailRow("Band", "2.4 GHz"))
        for (mhz in listOf(5180, 5200, 5825)) assertThat(band(mhz)).isEqualTo(DetailRow("Band", "5 GHz"))
        for (mhz in listOf(5955, 6115, 7115)) assertThat(band(mhz)).isEqualTo(DetailRow("Band", "6 GHz"))
        // A frequency in no Wi-Fi band is left out rather than guessed at.
        for (mhz in listOf(0, 5, 900, 3500, 60480)) assertThat(band(mhz)).isNull()
    }

    @Test fun `only the half that was reported is shown`() {
        val wifiOnly = connectivityOf(r2().copy(wifiStatus = WifiStatus.CONNECTED, wifiMbps = 866))!!
        assertThat(wifiOnly.cellular).isEmpty()
        assertThat(wifiOnly.summary).isEqualTo("Wi-Fi")
        assertThat(wifiOnly.wifi).containsExactly(DetailRow("Status", "Connected"), DetailRow("Link speed", "866 Mbps")).inOrder()

        val cellOnly = connectivityOf(r2().copy(cellCarrier = "Demo Mobile", cellDbm = -101))!!
        assertThat(cellOnly.wifi).isEmpty()
        assertThat(cellOnly.summary).isEqualTo("Cellular")
        assertThat(cellOnly.cellular).containsExactly(DetailRow("Carrier", "Demo Mobile"), DetailRow("Signal", "Poor · -101 dBm")).inOrder()

        // A network name with no status still counts as Wi-Fi in use.
        assertThat(connectivityOf(r2().copy(wifiSsid = "Garage"))!!.summary).isEqualTo("Wi-Fi")
    }

    @Test fun `a Wi-Fi link that is not up shows its status and nothing left over from the last connection`() {
        val texts = mapOf(
            WifiStatus.NOT_CONNECTED to "Not connected", WifiStatus.SCANNING to "Scanning", WifiStatus.CONNECTING to "Connecting",
            WifiStatus.DISCONNECTING to "Disconnecting", WifiStatus.CONNECTION_FAILED to "Connection failed",
            WifiStatus.DISABLED to "Off", WifiStatus.SCAN_FAILURE to "Scan failed",
        )
        assertThat(texts.keys + WifiStatus.CONNECTED).containsExactlyElementsIn(WifiStatus.entries)
        for ((status, text) in texts) {
            val connectivity = connectivityOf(linked().copy(wifiStatus = status))!!
            assertThat(connectivity.wifi).containsExactly(DetailRow("Status", text))
            // Only cellular is in use, so only cellular is named on the button.
            assertThat(connectivity.summary).isEqualTo("Cellular")
        }
        // With Wi-Fi down and no cellular reported, nothing is in use.
        assertThat(connectivityOf(r2().copy(wifiStatus = WifiStatus.NOT_CONNECTED))!!.summary).isEqualTo("Not connected")
    }

    @Test fun `the button never shows a signal figure`() {
        for (s in listOf(linked(), linked().copy(wifiStatus = WifiStatus.SCANNING), r2().copy(cellDbm = -70), r2().copy(wifiDbm = -40))) {
            assertThat(connectivityOf(s)!!.summary).doesNotContainMatch("[0-9]")
        }
    }

    @Test fun `connectivity changes nothing else on any screen`() {
        fun rest(state: VehicleViewState) = state.copy(connectivity = null)
        assertThat(rest(reduce(fresh(linked())))).isEqualTo(reduce(fresh(r2())))
        assertThat(rest(reduce(fresh(linked(r2Comfort()))))).isEqualTo(reduce(fresh(r2Comfort())))
        // Stale vehicle data keeps the last links on the screen, under the same warning as everything else.
        val stale = reduce(fresh(linked().copy(health = VehicleHealth.STALE)))
        assertThat(stale.connectivity).isEqualTo(reduce(fresh(linked())).connectivity)
        assertThat(stale.status).isEqualTo(StatusLine("Vehicle data stale", warning = true))
    }

    @Test fun `the vehicle's name is shown when reported, first in details beside the model and first when spoken`() {
        val state = reduce(fresh(r2().copy(vehicleName = "Juniper")))
        assertThat(state.vehicleName).isEqualTo("Juniper")
        val labels = state.details.map { it.label }
        assertThat(state.details).contains(DetailRow("Name", "Juniper"))
        assertThat(labels.indexOf("Name")).isEqualTo(labels.indexOf("Model") - 1)
        assertThat(state.contentDescription).startsWith("Juniper. Battery 76 percent")
    }

    @Test fun `with no name, or a blank one, every screen is as it was`() {
        for (name in listOf(null, "", "  ")) {
            val state = reduce(fresh(r2().copy(vehicleName = name)))
            assertThat(state.vehicleName).isNull()
            assertThat(state.details.map { it.label }).doesNotContain("Name")
            assertThat(state.contentDescription).startsWith("Rivian. Battery 76 percent")
        }
    }

    @Test fun `the name stays under every warning and is gone once nothing is set up`() {
        val named = r2().copy(vehicleName = "Juniper")
        for (issue in ReadIssue.entries) assertThat(reduce(fresh(named, issue)).vehicleName).isEqualTo("Juniper")
        assertThat(reduce(fresh(named, age = Duration.ofHours(49))).vehicleName).isEqualTo("Juniper")
        assertThat(reduce(fresh(named.copy(health = VehicleHealth.STALE))).vehicleName).isEqualTo("Juniper")
        assertThat(reduce(fresh(null, ReadIssue.MISSING_PACKAGE)).vehicleName).isNull()
        // Even if a reading were left behind.
        assertThat(reduce(fresh(named).copy(setup = SetupState.NOT_CONFIGURED)).vehicleName).isNull()
        assertThat(reduce(VehicleData()).contentDescription).startsWith("Rivian. Not set up")
    }

    @Test fun `the name changes no control and nothing else on any screen`() {
        fun rest(state: VehicleViewState) = state.copy(
            vehicleName = null,
            details = state.details.filter { it.label != "Name" },
            contentDescription = state.contentDescription.replace("Juniper", "Rivian"),
        )
        for (snapshot in listOf(r2(), r2Comfort(), r2(lock = LockState.UNLOCKED))) {
            assertThat(rest(reduce(fresh(snapshot.copy(vehicleName = "Juniper"))))).isEqualTo(reduce(fresh(snapshot)))
        }
    }

    @Test fun `the software version is a details row only when reported`() {
        assertThat(reduce(fresh(r2().copy(softwareVersion = "2026.46.0"))).details).contains(DetailRow("Software", "2026.46.0"))
        assertThat(reduce(fresh(r2())).details.map { it.label }).doesNotContain("Software")
        assertThat(reduce(fresh(r2().copy(softwareVersion = " "))).details.map { it.label }).doesNotContain("Software")
    }

    @Test fun `heat and alarm controls never take a tile slot`() {
        val full = reduce(fresh(r2Comfort()))
        assertThat(full.controls.map { it.id }).containsAtLeast(ControlId.STEERING_HEAT, ControlId.SEAT_HEAT, ControlId.ALARM)
        assertThat(full.tileControls.map { it.id }).containsExactly(ControlId.CLIMATE, ControlId.LOCK).inOrder()
        // Even on a vehicle with nothing else to show there.
        val only = VehicleSnapshot(steeringHeat = false, driverSeatHeat = HeatLevel.OFF, alarmSounding = false)
        assertThat(reduce(fresh(only)).controls).hasSize(3)
        assertThat(reduce(fresh(only)).tileControls).isEmpty()
    }

    @Test fun `a recent read of a stale vehicle still warns and offers nothing`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED).copy(health = VehicleHealth.STALE)))
        assertThat(state.status).isEqualTo(StatusLine("Vehicle data stale", warning = true))
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
        // The read itself was recent, so the footer time is not flagged.
        assertThat(state.lastReadWarning).isFalse()
    }

    @Test fun `unknown freshness stays read only`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED).copy(health = VehicleHealth.UNKNOWN)))
        assertThat(state.status.text).isEqualTo("Freshness unknown")
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `offline keeps cached values, warns and offers nothing`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED), ReadIssue.OFFLINE, age = Duration.ofMinutes(50)))
        assertThat(state.headline).isEqualTo("76% · 218 mi")
        assertThat(state.status).isEqualTo(StatusLine("HA offline", warning = true))
        assertThat(state.lastReadText).isEqualTo("3:22 PM")
        assertThat(state.lastReadWarning).isTrue()
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `each read failure has its own message`() {
        fun text(issue: ReadIssue) = reduce(fresh(r2(), issue)).status.text
        assertThat(ReadIssue.entries.map(::text).distinct()).hasSize(ReadIssue.entries.size)
        assertThat(text(ReadIssue.AUTH_EXPIRED)).isEqualTo("Sign in again")
        assertThat(text(ReadIssue.MISSING_PACKAGE)).isEqualTo("HA package missing")
    }

    @Test fun `thirty minutes without a read turns the state stale`() {
        val justFresh = reduce(fresh(r2(lock = LockState.UNLOCKED), age = Duration.ofMinutes(29)))
        assertThat(justFresh.controls.first { it.id == ControlId.LOCK }.press).isEqualTo(Press.OneTap(VehicleAction.LOCK))
        assertThat(justFresh.staleAt).isEqualTo(NOW.plus(Duration.ofMinutes(1)))

        val stale = reduce(fresh(r2(lock = LockState.UNLOCKED), age = Duration.ofMinutes(30)))
        assertThat(stale.status).isEqualTo(StatusLine("Not updated recently", warning = true))
        assertThat(stale.controls.map { it.press }.distinct()).containsExactly(Press.None)
        assertThat(stale.staleAt).isNull()
        assertThat(stale.lastReadWarning).isTrue()
    }

    @Test fun `older reads include the date`() {
        val state = reduce(fresh(r2(), ReadIssue.OFFLINE, age = Duration.ofHours(49)))
        assertThat(state.lastReadText).isEqualTo("Dec 14, 3:12 PM")
    }

    @Test fun `twenty-four hour watches get twenty-four hour times`() {
        val formatter = ReadTimeFormatter(ZoneOffset.UTC, use24Hour = true)
        assertThat(formatter.format(NOW, NOW)).isEqualTo("16:12")
    }

    @Test fun `an unsupported schema blocks controls and asks for an update`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED).copy(schemaVersion = 2)))
        assertThat(state.status).isEqualTo(StatusLine("Update this app", warning = true))
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `a missing or older schema points at the Home Assistant package, not the app`() {
        for (version in listOf(0, -1)) {
            val state = reduce(fresh(r2(lock = LockState.UNLOCKED).copy(schemaVersion = version)))
            assertThat(state.status).isEqualTo(StatusLine("Check HA package", warning = true))
            assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
        }
    }

    @Test fun `an unreadable reply from Home Assistant is its own warning and offers nothing`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED), issue = ReadIssue.BAD_RESPONSE))
        assertThat(state.status).isEqualTo(StatusLine("Unexpected HA reply", warning = true))
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `not configured shows setup and nothing else`() {
        val state = reduce(VehicleData())
        assertThat(state.needsSetup).isTrue()
        assertThat(state.controls).isEmpty()
        assertThat(state.ringFraction).isNull()
    }

    @Test fun `a vehicle with no controls still gets its readings`() {
        val telemetry = VehicleSnapshot(batteryPct = 64, rangeValue = 190, rangeUnit = DistanceUnit.MILES)
        val state = reduce(fresh(telemetry))
        assertThat(state.headline).isEqualTo("64% · 190 mi")
        assertThat(state.controls).isEmpty()
        assertThat(state.controlsNote).isNull()
    }

    @Test fun `the tile shows the first two controls in fixed order`() {
        assertThat(reduce(fresh(r2())).tileControls.map { it.id }).containsExactly(ControlId.CLIMATE, ControlId.LOCK).inOrder()
    }

    @Test fun `a locked watch gets status only controls and an explanation`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED)), secure = false)
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
        assertThat(state.controlsNote).contains("screen lock")
    }

    @Test fun `command progress and failures are reported distinctly`() {
        val data = fresh(r2())
        assertThat(reduce(data, CommandStatus.Pending(VehicleAction.CLIMATE_START, NOW)).status).isEqualTo(StatusLine("Starting climate…"))
        assertThat(reduce(data, CommandStatus.NotConfirmed(VehicleAction.CLIMATE_START)).status)
            .isEqualTo(StatusLine("Not confirmed • Check status", warning = true))
        assertThat(reduce(data, CommandStatus.Rejected(VehicleAction.LOCK, "Not available now")).status.text).isEqualTo("Not sent • Not available now")
        assertThat(reduce(data, CommandStatus.Offline(VehicleAction.LOCK)).status.text).isEqualTo("Not sent • HA offline")
        // An observed result shows the vehicle's own state, not a claim that we caused it.
        assertThat(reduce(data, CommandStatus.Observed(VehicleAction.LOCK)).status).isEqualTo(StatusLine("Locked · Charging"))
    }

    @Test fun `an unconfirmed command blocks further attempts`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED)), CommandStatus.NotConfirmed(VehicleAction.LOCK))
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }
}
