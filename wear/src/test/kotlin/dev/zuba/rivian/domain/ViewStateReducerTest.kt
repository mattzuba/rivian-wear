package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
        val state = reduce(fresh(r2().copy(chargeMinutesLeft = null)))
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

    @Test fun `the tip starts where the charge ends and shrinks to the gap that is left`() {
        assertThat(ringTip(0f)).isEqualTo(RingTip(startDegrees = 0f, sweepDegrees = 8f))
        assertThat(ringTip(0.5f)).isEqualTo(RingTip(startDegrees = 180f, sweepDegrees = 8f))
        val nearlyFull = checkNotNull(ringTip(0.99f))
        assertThat(nearlyFull.startDegrees).isWithin(0.001f).of(356.4f)
        assertThat(nearlyFull.sweepDegrees).isWithin(0.001f).of(3.6f)
        assertThat(ringTip(1f)).isNull()
        assertThat(ringTip(null)).isNull()
        assertThat(ringTip(Float.NaN)).isNull()
        for (pct in 0..99) {
            val tip = checkNotNull(ringTip(pct / 100f))
            assertWithMessage("$pct%").that(tip.startDegrees).isEqualTo(ringSweepDegrees(pct / 100f))
            assertWithMessage("$pct%").that(tip.sweepDegrees).isGreaterThan(0f)
            assertWithMessage("$pct%").that(tip.startDegrees + tip.sweepDegrees).isAtMost(360f)
        }
    }

    @Test fun `the ring shows charging only for a known charge in fresh, trusted, charging data`() {
        assertThat(reduce(fresh(r2())).ringCharging).isTrue()
        assertThat(reduce(fresh(r2().copy(batteryPct = 0))).ringCharging).isTrue()

        for (charge in ChargeState.entries - ChargeState.CHARGING + null) {
            assertWithMessage("$charge").that(reduce(fresh(r2().copy(chargeState = charge))).ringCharging).isFalse()
        }
        for (pct in listOf(null, 140, -3)) {
            assertWithMessage("battery $pct").that(reduce(fresh(r2().copy(batteryPct = pct))).ringCharging).isFalse()
        }
        for (issue in ReadIssue.entries) {
            assertWithMessage("$issue").that(reduce(fresh(r2(), issue)).ringCharging).isFalse()
        }
        for (health in VehicleHealth.entries - VehicleHealth.OK) {
            assertWithMessage("$health").that(reduce(fresh(r2().copy(health = health))).ringCharging).isFalse()
        }
        assertThat(reduce(fresh(r2().copy(schemaVersion = SUPPORTED_SCHEMA_VERSION + 1))).ringCharging).isFalse()
        assertThat(reduce(fresh(r2(), age = STALE_AFTER.minusSeconds(1))).ringCharging).isTrue()
        assertThat(reduce(fresh(r2(), age = STALE_AFTER)).ringCharging).isFalse()
        assertThat(reduce(fresh(null)).ringCharging).isFalse()
        assertThat(reduce(VehicleData(SetupState.NOT_CONFIGURED, r2(), NOW, null)).ringCharging).isFalse()
    }

    @Test fun `the mark is centered on the charge limit, and there is none at 100 percent or without a limit`() {
        // 2° of white with 1° of black on each side.
        assertThat(ringMark(0.5f)).isEqualTo(RingMark(startDegrees = 179f, sweepDegrees = 2f, gapStartDegrees = 178f, gapSweepDegrees = 4f))
        for ((pct, center) in listOf(1 to 3.6f, 50 to 180f, 80 to 288f, 99 to 356.4f)) {
            val mark = checkNotNull(ringMark(pct / 100f))
            assertWithMessage("$pct%: start").that(mark.startDegrees).isWithin(0.001f).of(center - 1f)
            assertWithMessage("$pct%: length").that(mark.sweepDegrees).isEqualTo(2f)
            assertWithMessage("$pct%: start of the gap").that(mark.gapStartDegrees).isWithin(0.001f).of(center - 2f)
            assertWithMessage("$pct%: length with both gaps").that(mark.gapSweepDegrees).isEqualTo(4f)
        }
        // No limit that gets a mark brings it across the top of the ring.
        for (pct in 1..99) {
            val mark = checkNotNull(ringMark(pct / 100f))
            assertWithMessage("$pct%").that(mark.gapStartDegrees).isGreaterThan(0f)
            assertWithMessage("$pct%").that(mark.gapStartDegrees + mark.gapSweepDegrees).isLessThan(360f)
        }
        for (none in listOf(1f, null, 0f, Float.NaN)) assertWithMessage("$none").that(ringMark(none)).isNull()
    }

    @Test fun `the ring marks a limit of 1 to 99 percent whenever the battery level is known`() {
        fun limit(pct: Int?, battery: Int? = 76, charge: ChargeState? = ChargeState.CHARGING) =
            reduce(fresh(r2().copy(batteryPct = battery, chargeLimitPct = pct, chargeState = charge))).ringLimitFraction
        assertThat(listOf(1, 50, 80, 99).map { limit(it) }).containsExactly(0.01f, 0.5f, 0.8f, 0.99f).inOrder()
        for (none in listOf(100, null, 0, -5, 101)) assertWithMessage("limit $none").that(limit(none)).isNull()
        for (battery in listOf(0, 79, 80, 81, 100)) assertWithMessage("battery $battery").that(limit(80, battery)).isEqualTo(0.8f)
        for (battery in listOf(null, 140, -3)) assertWithMessage("battery $battery").that(limit(80, battery)).isNull()
        // Plugged in or not.
        for (charge in ChargeState.entries + null) assertWithMessage("$charge").that(limit(80, charge = charge)).isEqualTo(0.8f)
    }

    @Test fun `the mark stays wherever the last charge stays on screen, and setup has none`() {
        val kept = ReadIssue.entries.map { fresh(r2(), it) } +
            (VehicleHealth.entries - VehicleHealth.OK).map { fresh(r2().copy(health = it)) } +
            fresh(r2(), age = STALE_AFTER) + fresh(r2(), ReadIssue.OFFLINE, Duration.ofDays(2)) +
            fresh(r2().copy(schemaVersion = SUPPORTED_SCHEMA_VERSION + 1))
        for (data in kept) {
            val state = reduce(data)
            assertWithMessage("$data").that(state.status.warning).isTrue()
            assertWithMessage("$data").that(state.ringFraction).isEqualTo(0.76f)
            assertWithMessage("$data").that(state.ringLimitFraction).isEqualTo(0.8f)
        }
        assertThat(reduce(fresh(null)).ringLimitFraction).isNull()
        assertThat(reduce(VehicleData(SetupState.NOT_CONFIGURED, r2(), NOW, null)).ringLimitFraction).isNull()
    }

    @Test fun `the spoken description says the charge limit after the battery level, also at 100 percent`() {
        fun spoken(limit: Int?, battery: Int? = 76) = reduce(fresh(r2().copy(batteryPct = battery, chargeLimitPct = limit))).contentDescription
        assertThat(spoken(80)).isEqualTo("Rivian. Battery 76 percent, charge limit 80 percent, range 218 mi. Locked. Charging, done at 4:54 PM. Last read 4:12 PM.")
        assertThat(spoken(100)).contains("Battery 76 percent, charge limit 100 percent, range")
        for (none in listOf(null, 0, 101)) assertWithMessage("limit $none").that(spoken(none)).contains("Battery 76 percent, range")
        // Without a battery level there is no mark, and the limit alone is not said either.
        assertThat(spoken(80, battery = null)).contains("Battery unknown, range")
        assertThat(reduce(fresh(r2(), ReadIssue.OFFLINE)).contentDescription).contains("charge limit 80 percent")
    }

    @Test fun `the charge limit changes nothing but the mark, its row and the spoken description`() {
        fun rest(limit: Int?) = reduce(fresh(r2().copy(chargeLimitPct = limit)))
            .let { it.copy(ringLimitFraction = null, details = it.details.filter { row -> row.label != "Charge to" }, contentDescription = "") }
        for (limit in listOf(1, 80, 100)) assertThat(rest(limit)).isEqualTo(rest(null))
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
        assertThat(reduce(fresh(r2().copy(chargeState = ChargeState.CHARGING, chargeMinutesLeft = null))).status.text).isEqualTo("Locked · Charging")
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
        fun state(kw: Double?, charge: ChargeState = ChargeState.CHARGING) = reduce(fresh(r2().copy(chargePowerKw = kw, chargeState = charge, chargeMinutesLeft = null)))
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
        assertThat(reduce(fresh(r2(lock = null).copy(chargePowerKw = 11.5, chargeMinutesLeft = null))).status.text).isEqualTo("Charging 11.5 kW")
        // A leftover number while not charging is not shown.
        for (charge in listOf(ChargeState.PLUGGED_IDLE, ChargeState.COMPLETE, ChargeState.UNPLUGGED, ChargeState.FAULT)) {
            assertThat(state(11.5, charge).status.text).doesNotContain("kW")
            assertThat(state(11.5, charge).details.map { it.label }).doesNotContain("Charging speed")
        }
    }

    // ---- When charging will finish. NOW is 4:12 PM. ----

    private fun chargingFor(minutes: Int?, kw: Double? = 187.4) = r2().copy(chargeMinutesLeft = minutes, chargePowerKw = kw)

    @Test fun `while charging the status says the power and when it will finish, as far as they are known`() {
        fun text(minutes: Int?, kw: Double?) = reduce(fresh(chargingFor(minutes, kw))).status
        assertThat(text(88, 187.4).text).isEqualTo("Locked • 187 kW · 5:40 PM")
        assertThat(text(88, null).text).isEqualTo("Locked • Done 5:40 PM")
        assertThat(text(null, 187.4)).isEqualTo(StatusLine("Locked • Charging 187 kW"))
        assertThat(text(null, null)).isEqualTo(StatusLine("Locked · Charging"))
        // Nothing flowing yet counts as no power.
        assertThat(text(88, 0.0).text).isEqualTo("Locked • Done 5:40 PM")
        // With no lock state the charging part stands alone.
        assertThat(reduce(fresh(r2(lock = null).copy(chargeMinutesLeft = 88, chargePowerKw = 187.4))).status.text).isEqualTo("187 kW · 5:40 PM")
    }

    @Test fun `the finish time counts from the last read, so it stays put while the reading ages`() {
        for (age in listOf(0L, 10, 29)) {
            val state = reduce(fresh(chargingFor(88 + age.toInt()), age = Duration.ofMinutes(age)))
            assertWithMessage("read $age minutes ago").that(state.status.text).isEqualTo("Locked • 187 kW · 5:40 PM")
        }
    }

    @Test fun `no minutes left, or a finish that has passed, is no finish time`() {
        for (minutes in listOf(null, 0, -5)) {
            assertWithMessage("$minutes").that(reduce(fresh(chargingFor(minutes))).status.text).isEqualTo("Locked • Charging 187 kW")
        }
        fun readTwentyMinutesAgo(minutes: Int) = reduce(fresh(chargingFor(minutes), age = Duration.ofMinutes(20))).status.text
        assertThat(readTwentyMinutesAgo(19)).isEqualTo("Locked • Charging 187 kW")
        assertThat(readTwentyMinutesAgo(20)).isEqualTo("Locked • Charging 187 kW")
        assertThat(readTwentyMinutesAgo(21)).isEqualTo("Locked • 187 kW · 4:13 PM")
    }

    @Test fun `a finish a day or more ahead is not shown, because a time alone would mislead`() {
        val day = 24 * 60
        assertThat(reduce(fresh(chargingFor(day - 1))).status.text).isEqualTo("Locked • 187 kW · 4:11 PM")
        assertThat(reduce(fresh(chargingFor(day))).status.text).isEqualTo("Locked • Charging 187 kW")
        // A day from now, not from the read.
        assertThat(reduce(fresh(chargingFor(day + 9), age = Duration.ofMinutes(10))).status.text).isEqualTo("Locked • 187 kW · 4:11 PM")
        assertThat(reduce(fresh(chargingFor(day + 10), age = Duration.ofMinutes(10))).status.text).isEqualTo("Locked • Charging 187 kW")
    }

    @Test fun `a finish after midnight is still only a time, in the watch's own format`() {
        val overnight = fresh(chargingFor(9 * 60 + 53, 11.5))
        assertThat(reduce(overnight).status.text).isEqualTo("Locked • 12 kW · 2:05 AM")
        val on24Hours = ViewStateReducer.reduce(overnight, CommandStatus.Idle, NOW, true, ReadTimeFormatter(ZoneOffset.UTC, use24Hour = true))
        assertThat(on24Hours.status.text).isEqualTo("Locked • 12 kW · 2:05")
        assertThat(on24Hours.contentDescription).contains("done at 2:05.")
        val evening = ViewStateReducer.reduce(fresh(chargingFor(88)), CommandStatus.Idle, NOW, true, ReadTimeFormatter(ZoneOffset.UTC, use24Hour = true))
        assertThat(evening.status.text).isEqualTo("Locked • 187 kW · 17:40")
    }

    @Test fun `power beside a time is whole from 10 kW up, and details keeps its decimal`() {
        fun state(kw: Double) = reduce(fresh(chargingFor(88, kw)))
        for ((kw, shown) in listOf(7.24 to "7.2 kW", 9.9 to "9.9 kW", 9.97 to "10 kW", 10.0 to "10 kW", 10.4 to "10 kW", 11.5 to "12 kW", 187.4 to "187 kW")) {
            assertWithMessage("$kw").that(state(kw).status.text).isEqualTo("Locked • $shown · 5:40 PM")
        }
        assertThat(state(11.5).details).contains(DetailRow("Charging speed", "11.5 kW"))
    }

    @Test fun `a finish time shows in no other charge state, and never in place of a warning or a command`() {
        fun assertNoTime(why: String, state: VehicleViewState) {
            assertWithMessage(why).that(state.status.text).doesNotContain("5:40")
            assertWithMessage("$why, spoken").that(state.contentDescription).doesNotContain("5:40")
        }
        val charging = chargingFor(88)
        for (charge in ChargeState.entries - ChargeState.CHARGING + null) assertNoTime("$charge", reduce(fresh(charging.copy(chargeState = charge))))
        for (issue in ReadIssue.entries) assertNoTime("$issue", reduce(fresh(charging, issue)))
        for (health in VehicleHealth.entries - VehicleHealth.OK) assertNoTime("$health", reduce(fresh(charging.copy(health = health))))
        assertNoTime("newer schema", reduce(fresh(charging.copy(schemaVersion = SUPPORTED_SCHEMA_VERSION + 1))))
        // Read just long enough ago to be old, and still due to finish at 5:40.
        assertNoTime("old read", reduce(fresh(chargingFor(88 + STALE_AFTER.toMinutes().toInt()), age = STALE_AFTER)))
        val commands = listOf(
            CommandStatus.Pending(VehicleAction.LOCK, NOW), CommandStatus.NotConfirmed(VehicleAction.LOCK),
            CommandStatus.Rejected(VehicleAction.LOCK, "Not available now"), CommandStatus.Offline(VehicleAction.LOCK),
        )
        for (command in commands) assertNoTime("$command", reduce(fresh(charging), command))
        // A jammed lock shares the line with the charging part, as it always has, and comes first.
        val jammed = reduce(fresh(charging.copy(lockState = LockState.JAMMED))).status
        assertThat(jammed.text).isEqualTo("Lock jammed • 187 kW · 5:40 PM")
        assertThat(jammed.warning).isTrue()
    }

    @Test fun `the finish time is spoken in words`() {
        fun spoken(minutes: Int?, kw: Double?) = reduce(fresh(chargingFor(minutes, kw))).contentDescription
        assertThat(spoken(88, 187.4)).isEqualTo("Rivian. Battery 76 percent, charge limit 80 percent, range 218 mi. Locked. Charging at 187 kilowatts, done at 5:40 PM. Last read 4:12 PM.")
        assertThat(spoken(88, 7.24)).contains(". Charging at 7.2 kilowatts, done at 5:40 PM. ")
        assertThat(spoken(88, 1.0)).contains(". Charging at 1 kilowatt, done at 5:40 PM. ")
        assertThat(spoken(88, null)).contains(". Locked. Charging, done at 5:40 PM. ")
        // Without a finish time it is what it was.
        assertThat(spoken(null, 187.4)).contains(". Locked • Charging 187 kW. ")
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

    private val allOk = TirePosition.entries.associateWith { TireStatus.OK }

    private fun pressures(frontLeft: Double, frontRight: Double, rearLeft: Double, rearRight: Double) =
        TirePosition.entries.zip(listOf(frontLeft, frontRight, rearLeft, rearRight)).toMap()

    private fun tired(
        s: VehicleSnapshot = r2(),
        unit: PressureUnit? = PressureUnit.PSI,
        pressures: Map<TirePosition, Double> = pressures(42.3, 42.0, 43.1, 42.8),
        statuses: Map<TirePosition, TireStatus> = allOk,
    ) = s.copy(tireUnit = unit, tirePressures = pressures, tireStatuses = statuses)

    private fun tiresOf(s: VehicleSnapshot) = reduce(fresh(s)).tires

    @Test fun `tires list all four with their unit named once`() {
        assertThat(tiresOf(tired())).isEqualTo(
            TiresUi(
                title = "Tires · psi",
                summary = "All OK",
                warning = false,
                body = BodyShape.SUV,
                tires = listOf(
                    TireUi(TirePosition.FRONT_LEFT, "42", null, false, "Front left, 42 psi"),
                    TireUi(TirePosition.FRONT_RIGHT, "42", null, false, "Front right, 42 psi"),
                    TireUi(TirePosition.REAR_LEFT, "43", null, false, "Rear left, 43 psi"),
                    TireUi(TirePosition.REAR_RIGHT, "43", null, false, "Rear right, 43 psi"),
                ),
            ),
        )
    }

    @Test fun `with no pressure and no status there are no tires at all`() {
        // An older Home Assistant package, or a vehicle that reports neither.
        assertThat(tiresOf(r2())).isNull()
        assertThat(reduce(fresh(null, ReadIssue.MISSING_PACKAGE)).tires).isNull()
        assertThat(reduce(VehicleData()).tires).isNull()
        assertThat(reduce(fresh(tired()).copy(setup = SetupState.NOT_CONFIGURED)).tires).isNull()
        // A unit without a figure, a figure without a unit, and figures no tire has are not readings.
        assertThat(tiresOf(r2().copy(tireUnit = PressureUnit.PSI))).isNull()
        assertThat(tiresOf(tired(unit = null, statuses = emptyMap()))).isNull()
        assertThat(tiresOf(tired(pressures = pressures(-1.0, 99.0, Double.NaN, Double.POSITIVE_INFINITY), statuses = emptyMap()))).isNull()
        // Either one alone is enough.
        assertThat(tiresOf(tired(statuses = emptyMap()))).isNotNull()
        assertThat(tiresOf(tired(pressures = emptyMap()))).isNotNull()
    }

    @Test fun `each status has its own words, and only a warning has any`() {
        val expected = mapOf(
            TireStatus.OK to (null to "Rear left, 36 psi"),
            TireStatus.WARNING_SOFT to ("Check" to "Rear left, 36 psi, check"),
            TireStatus.WARNING_HARD to ("Check now" to "Rear left, 36 psi, check now"),
            TireStatus.WARNING_PUNCTURE to ("Puncture" to "Rear left, 36 psi, puncture"),
        )
        assertThat(expected.keys).containsExactlyElementsIn(TireStatus.entries)
        for ((status, words) in expected) {
            val tires = tiresOf(tired(pressures = pressures(42.0, 42.0, 36.0, 42.0), statuses = allOk + (TirePosition.REAR_LEFT to status)))!!
            val warned = status != TireStatus.OK
            assertThat(tires.tires[2]).isEqualTo(TireUi(TirePosition.REAR_LEFT, "36", words.first, warned, words.second))
            assertThat(tires.warning).isEqualTo(warned)
            assertThat(tires.tires.count { it.warning }).isEqualTo(if (warned) 1 else 0)
            assertThat(tires.summary).isEqualTo(words.first?.let { "Rear left · $it" } ?: "All OK")
        }
    }

    @Test fun `a pressure is never judged, however low or high`() {
        for (psi in listOf(0.0, 3.0, 87.0)) {
            val tires = tiresOf(tired(pressures = TirePosition.entries.associateWith { psi }))!!
            assertThat(tires.warning).isFalse()
            assertThat(tires.summary).isEqualTo("All OK")
        }
        // Zero can be a flat tire: it is a figure, not a missing one.
        assertThat(tiresOf(tired(pressures = pressures(0.0, 42.0, 42.0, 42.0)))!!.tires[0].figure).isEqualTo("0")
    }

    @Test fun `the button names the one tire that warns, or the worst warning and how many tires warn`() {
        val soft = TireStatus.WARNING_SOFT
        val hard = TireStatus.WARNING_HARD
        val puncture = TireStatus.WARNING_PUNCTURE
        fun summary(vararg statuses: TireStatus?) = tiresOf(
            tired(statuses = TirePosition.entries.zip(statuses).mapNotNull { (position, status) -> status?.let { position to it } }.toMap()),
        )!!.summary
        val ok = TireStatus.OK
        assertThat(summary(soft, ok, ok, ok)).isEqualTo("Front left · Check")
        assertThat(summary(ok, hard, ok, ok)).isEqualTo("Front right · Check now")
        assertThat(summary(ok, ok, puncture, ok)).isEqualTo("Rear left · Puncture")
        assertThat(summary(ok, ok, ok, soft)).isEqualTo("Rear right · Check")

        assertThat(summary(soft, soft, ok, ok)).isEqualTo("Check · 2 tires")
        assertThat(summary(soft, hard, ok, ok)).isEqualTo("Check now · 2 tires")
        assertThat(summary(hard, soft, soft, ok)).isEqualTo("Check now · 3 tires")
        assertThat(summary(puncture, hard, soft, soft)).isEqualTo("Puncture · 4 tires")
        assertThat(summary(ok, soft, ok, puncture)).isEqualTo("Puncture · 2 tires")
        // A warning comes before a missing reading.
        assertThat(summary(null, puncture, null, ok)).isEqualTo("Front right · Puncture")
        // Never a direction the vehicle did not give.
        assertThat(summary(hard, hard, hard, hard)).doesNotContain("Low")
    }

    @Test fun `all OK needs a pressure and an OK from all four`() {
        for (missing in TirePosition.entries) {
            val noPressure = tiresOf(tired(pressures = pressures(42.0, 42.0, 42.0, 42.0) - missing))!!
            assertThat(noPressure.summary).isEqualTo("Some readings missing")
            assertThat(noPressure.warning).isFalse()
            val tire = noPressure.tires.single { it.position == missing }
            assertThat(tire.figure).isEqualTo("—")
            assertThat(tire.spoken).endsWith(", pressure not reported")

            // A tire with no status says nothing more on the screen, but the button does not vouch for it.
            val noStatus = tiresOf(tired(statuses = allOk - missing))!!
            assertThat(noStatus.summary).isEqualTo("Some readings missing")
            assertThat(noStatus.tires).isEqualTo(tiresOf(tired())!!.tires)
        }
        assertThat(tiresOf(tired(statuses = emptyMap()))!!.summary).isEqualTo("Some readings missing")
        // Statuses alone: no figures, so no unit to name either.
        val noFigures = tiresOf(tired(pressures = emptyMap(), statuses = allOk + (TirePosition.REAR_RIGHT to TireStatus.WARNING_PUNCTURE)))!!
        assertThat(noFigures.title).isEqualTo("Tires")
        assertThat(noFigures.tires.map { it.figure }.toSet()).containsExactly("—")
        assertThat(noFigures.tires[3].spoken).isEqualTo("Rear right, pressure not reported, puncture")
    }

    @Test fun `figures are rounded for their unit`() {
        fun figures(unit: PressureUnit, vararg values: Double) = values.map { value ->
            tiresOf(tired(unit = unit, pressures = mapOf(TirePosition.FRONT_LEFT to value)))!!.let { it.title to it.tires[0].figure }
        }
        assertThat(figures(PressureUnit.PSI, 35.4, 35.5, 0.0, 0.4, 87.1).map { it.second }).containsExactly("35", "36", "0", "0", "87").inOrder()
        assertThat(figures(PressureUnit.KPA, 247.6, 290.0, 600.0).map { it.second }).containsExactly("248", "290", "600").inOrder()
        assertThat(figures(PressureUnit.BAR, 2.44, 2.46, 2.96, 3.0, 0.0, 6.0).map { it.second })
            .containsExactly("2.4", "2.5", "3.0", "3.0", "0.0", "6.0").inOrder()
        assertThat(figures(PressureUnit.BAR, 2.5).single().first).isEqualTo("Tires · bar")
        assertThat(figures(PressureUnit.KPA, 250.0).single().first).isEqualTo("Tires · kPa")
        assertThat(tiresOf(tired(unit = PressureUnit.BAR, pressures = pressures(2.9, 2.9, 3.0, 3.0)))!!.tires[2].spoken).isEqualTo("Rear left, 3.0 bar")
    }

    @Test fun `a tailgate is drawn as a pickup and everything else as an SUV`() {
        assertThat(tiresOf(tired().copy(rearKind = RearKind.TAILGATE))!!.body).isEqualTo(BodyShape.PICKUP)
        assertThat(tiresOf(tired().copy(rearKind = RearKind.LIFTGATE))!!.body).isEqualTo(BodyShape.SUV)
        assertThat(tiresOf(tired().copy(rearKind = RearKind.NONE))!!.body).isEqualTo(BodyShape.SUV)
    }

    @Test fun `tires change nothing else on any screen`() {
        val punctured = allOk + (TirePosition.REAR_LEFT to TireStatus.WARNING_PUNCTURE)
        for (snapshot in listOf(r2(), r2Comfort(), r2(lock = LockState.UNLOCKED))) for (statuses in listOf(allOk, punctured, emptyMap())) {
            val state = reduce(fresh(tired(snapshot, statuses = statuses)))
            assertThat(state.tires).isNotNull()
            // Controls, tile controls, status, headline, details and the spoken description among them.
            assertThat(state.copy(tires = null)).isEqualTo(reduce(fresh(snapshot)))
        }
        // Stale vehicle data keeps the last figures on the screen, under the same warning as everything else.
        val stale = reduce(fresh(tired().copy(health = VehicleHealth.STALE)))
        assertThat(stale.tires).isEqualTo(tiresOf(tired()))
        assertThat(stale.status).isEqualTo(StatusLine("Vehicle data stale", warning = true))
    }

    private val allClosed = DoorPosition.entries.associateWith { ClosureState.CLOSED }

    private fun doored(
        s: VehicleSnapshot = r2(),
        doors: Map<DoorPosition, ClosureState> = allClosed,
        frunk: ClosureState? = ClosureState.CLOSED,
        rear: ClosureState? = ClosureState.CLOSED,
    ) = s.copy(doors = doors, frunkState = frunk, rearState = rear)

    private fun doorsOf(s: VehicleSnapshot) = reduce(fresh(s)).doors

    @Test fun `doors list the four doors, the frunk and the rear, each at its own place`() {
        val state = doorsOf(
            doored(
                doors = mapOf(
                    DoorPosition.FRONT_LEFT to ClosureState.CLOSED, DoorPosition.FRONT_RIGHT to ClosureState.OPEN,
                    DoorPosition.REAR_RIGHT to ClosureState.CLOSED,
                ),
                frunk = ClosureState.OPENING,
            ),
        )
        assertThat(state).isEqualTo(
            DoorsUi(
                summary = "2 open",
                body = BodyShape.SUV,
                openings = listOf(
                    OpeningUi(Opening.FRONT_LEFT_DOOR, null, "Closed", reported = true, open = false, spoken = "Front left door, closed"),
                    OpeningUi(Opening.FRONT_RIGHT_DOOR, null, "Open", reported = true, open = true, spoken = "Front right door, open"),
                    OpeningUi(Opening.REAR_LEFT_DOOR, null, "—", reported = false, open = false, spoken = "Rear left door, not reported"),
                    OpeningUi(Opening.REAR_RIGHT_DOOR, null, "Closed", reported = true, open = false, spoken = "Rear right door, closed"),
                    OpeningUi(Opening.FRUNK, "Frunk", "Opening…", reported = true, open = true, spoken = "Frunk, opening"),
                    OpeningUi(Opening.REAR, "Liftgate", "Closed", reported = true, open = false, spoken = "Liftgate, closed"),
                ),
            ),
        )
    }

    @Test fun `each door follows its own reading`() {
        val expected = mapOf(
            DoorPosition.FRONT_LEFT to (Opening.FRONT_LEFT_DOOR to "Front left open"),
            DoorPosition.FRONT_RIGHT to (Opening.FRONT_RIGHT_DOOR to "Front right open"),
            DoorPosition.REAR_LEFT to (Opening.REAR_LEFT_DOOR to "Rear left open"),
            DoorPosition.REAR_RIGHT to (Opening.REAR_RIGHT_DOOR to "Rear right open"),
        )
        assertThat(expected.keys).containsExactlyElementsIn(DoorPosition.entries)
        for ((position, words) in expected) {
            val state = doorsOf(doored(doors = allClosed + (position to ClosureState.OPEN)))!!
            assertThat(state.openings.filter { it.open }.map { it.opening }).containsExactly(words.first)
            assertThat(state.summary).isEqualTo(words.second)
        }
    }

    @Test fun `with none of the four doors reported there are no doors at all`() {
        // An older Home Assistant package reports the frunk and the rear, and nothing about doors.
        assertThat(doorsOf(r2())).isNull()
        assertThat(doorsOf(doored(doors = emptyMap(), frunk = ClosureState.OPEN, rear = ClosureState.OPEN))).isNull()
        for (state in listOf(ClosureState.UNKNOWN, ClosureState.UNAVAILABLE)) {
            assertThat(doorsOf(doored(doors = DoorPosition.entries.associateWith { state }))).isNull()
        }
        assertThat(reduce(fresh(null, ReadIssue.MISSING_PACKAGE)).doors).isNull()
        assertThat(reduce(VehicleData()).doors).isNull()
        assertThat(reduce(fresh(doored()).copy(setup = SetupState.NOT_CONFIGURED)).doors).isNull()
        // Any one of them is enough.
        for (position in DoorPosition.entries) assertThat(doorsOf(doored(doors = mapOf(position to ClosureState.CLOSED)))).isNotNull()
    }

    @Test fun `every state of a door, the frunk and the rear has its text, its drawing and its spoken words`() {
        class Expected(val text: String, val open: Boolean, val spoken: String, val button: String)
        val states = mapOf(
            ClosureState.OPEN to Expected("Open", true, "open", "open"),
            ClosureState.OPENING to Expected("Opening…", true, "opening", "opening"),
            ClosureState.CLOSING to Expected("Closing…", true, "closing", "closing"),
            ClosureState.CLOSED to Expected("Closed", false, "closed", "All closed"),
            ClosureState.UNKNOWN to Expected("—", false, "not reported", "Some not reported"),
            ClosureState.UNAVAILABLE to Expected("—", false, "not reported", "Some not reported"),
            null to Expected("—", false, "not reported", "Some not reported"),
        )
        assertThat(states.keys).containsAtLeastElementsIn(ClosureState.entries)
        for ((state, expected) in states) {
            val door = doorsOf(doored(doors = if (state == null) allClosed - DoorPosition.REAR_LEFT else allClosed + (DoorPosition.REAR_LEFT to state)))!!
            val frunk = doorsOf(doored(frunk = state))!!
            val liftgate = doorsOf(doored(rear = state))!!
            val tailgate = doorsOf(doored(rear = state).copy(rearKind = RearKind.TAILGATE))!!
            for ((doors, opening, names) in listOf(
                Triple(door, Opening.REAR_LEFT_DOOR, "Rear left door" to "Rear left"),
                Triple(frunk, Opening.FRUNK, "Frunk" to "Frunk"),
                Triple(liftgate, Opening.REAR, "Liftgate" to "Liftgate"),
                Triple(tailgate, Opening.REAR, "Tailgate" to "Tailgate"),
            )) {
                val (spokenName, buttonName) = names
                val it = doors.openings.single { it.opening == opening }
                assertWithMessage("$opening $state").that(it.text).isEqualTo(expected.text)
                assertWithMessage("$opening $state").that(it.open).isEqualTo(expected.open)
                assertWithMessage("$opening $state").that(it.reported).isEqualTo(expected.text != "—")
                assertWithMessage("$opening $state").that(it.spoken).isEqualTo("$spokenName, ${expected.spoken}")
                assertWithMessage("$opening $state").that(doors.summary).isEqualTo(if (expected.open) "$buttonName ${expected.button}" else expected.button)
                assertWithMessage("$opening $state, the others").that(doors.openings.filter { it.opening != opening }.map { it.text }.toSet()).containsExactly("Closed")
            }
        }
    }

    @Test fun `the button counts what is open, and that comes before what is missing`() {
        fun summary(s: VehicleSnapshot) = doorsOf(s)!!.summary
        val open = ClosureState.OPEN
        val two = allClosed + (DoorPosition.FRONT_LEFT to open) + (DoorPosition.REAR_RIGHT to open)
        assertThat(summary(doored(doors = two))).isEqualTo("2 open")
        assertThat(summary(doored(doors = two, rear = ClosureState.CLOSING))).isEqualTo("3 open")
        assertThat(summary(doored(doors = DoorPosition.entries.associateWith { open }, frunk = open, rear = open))).isEqualTo("6 open")
        // One open while another is not reported.
        assertThat(summary(doored(doors = mapOf(DoorPosition.FRONT_LEFT to open)))).isEqualTo("Front left open")
        assertThat(summary(doored(frunk = null, rear = open))).isEqualTo("Liftgate open")
        assertThat(summary(doored(doors = two - DoorPosition.REAR_LEFT, frunk = null))).isEqualTo("2 open")
    }

    @Test fun `all closed is said only when every single one was reported closed`() {
        val states = listOf(null) + ClosureState.entries
        // Every state of one door, the frunk and the rear together, for a vehicle with and without a rear opening.
        for (kind in RearKind.entries) for (door in states) for (frunk in states) for (rear in states) {
            val doors = if (door == null) allClosed - DoorPosition.FRONT_RIGHT else allClosed + (DoorPosition.FRONT_RIGHT to door)
            val state = doorsOf(doored(doors = doors, frunk = frunk, rear = rear).copy(rearKind = kind))!!
            val shown = listOfNotNull(door ?: ClosureState.UNKNOWN, frunk ?: ClosureState.UNKNOWN, (rear ?: ClosureState.UNKNOWN).takeIf { kind != RearKind.NONE })
            assertWithMessage("$kind $door $frunk $rear").that(state.summary == "All closed").isEqualTo(shown.all { it == ClosureState.CLOSED })
            assertThat(state.summary == "All closed").isEqualTo(state.openings.all { it.text == "Closed" })
        }
        for (missing in DoorPosition.entries) assertThat(doorsOf(doored(doors = allClosed - missing))!!.summary).isEqualTo("Some not reported")
    }

    @Test fun `the rear is named after the model, and a vehicle without one has no rear entry`() {
        val liftgate = doorsOf(doored())!!
        assertThat(liftgate.body).isEqualTo(BodyShape.SUV)
        assertThat(liftgate.openings.last().caption).isEqualTo("Liftgate")
        val tailgate = doorsOf(doored().copy(rearKind = RearKind.TAILGATE))!!
        assertThat(tailgate.body).isEqualTo(BodyShape.PICKUP)
        assertThat(tailgate.openings.last().caption).isEqualTo("Tailgate")
        val none = doorsOf(doored(rear = null).copy(rearKind = RearKind.NONE))!!
        assertThat(none.body).isEqualTo(BodyShape.SUV)
        assertThat(none.openings.map { it.opening }).containsExactlyElementsIn(Opening.entries - Opening.REAR).inOrder()
        // Not missing: there is nothing to report.
        assertThat(none.summary).isEqualTo("All closed")
    }

    /** Everything but the three things an open door, frunk or rear may change. */
    private fun restOf(state: VehicleViewState) = state.copy(doors = null, status = StatusLine(""), contentDescription = "")

    @Test fun `doors change nothing but the status line, and that only when one is open`() {
        val open = DoorPosition.entries.associateWith { ClosureState.OPEN }
        for (snapshot in listOf(r2(), r2Comfort(), r2(lock = LockState.UNLOCKED))) {
            val without = reduce(fresh(snapshot))
            for (doors in listOf(allClosed, allClosed - DoorPosition.REAR_LEFT)) {
                val state = reduce(fresh(snapshot.copy(doors = doors)))
                assertThat(state.doors).isNotNull()
                // Status and the spoken description among them: closed or not reported is never said there.
                assertThat(state.copy(doors = null)).isEqualTo(without)
            }
            val state = reduce(fresh(snapshot.copy(doors = open)))
            assertThat(state.status.parts.last()).isEqualTo("4 open")
            assertThat(restOf(state)).isEqualTo(restOf(without))
        }
        // Stale vehicle data keeps the last states on the screen, under the same warning as everything else.
        val stale = reduce(fresh(doored(doors = open).copy(health = VehicleHealth.STALE)))
        assertThat(stale.doors).isEqualTo(doorsOf(doored(doors = open)))
        assertThat(stale.status).isEqualTo(StatusLine("Vehicle data stale", warning = true))
    }

    // ---- What is open, in the status line ----

    /** Parked, unplugged and with everything closed, so that only what a test opens is in the status. */
    private fun parked(
        doors: Map<DoorPosition, ClosureState> = allClosed,
        frunk: ClosureState? = ClosureState.CLOSED,
        rear: ClosureState? = ClosureState.CLOSED,
        lock: LockState? = LockState.LOCKED,
        rearKind: RearKind = RearKind.LIFTGATE,
    ) = r2(lock = lock, frunk = frunk, rear = rear).copy(doors = doors, rearKind = rearKind, chargeState = ChargeState.UNPLUGGED)

    private fun statusOf(s: VehicleSnapshot) = reduce(fresh(s)).status

    @Test fun `the status says each thing that is open, in each state, with the words of the Doors button`() {
        val words = mapOf(ClosureState.OPEN to "open", ClosureState.OPENING to "opening", ClosureState.CLOSING to "closing")
        for (state in ClosureState.entries + null) {
            val cases = DoorPosition.entries.zip(listOf("Front left", "Front right", "Rear left", "Rear right")).map { (position, name) ->
                name to parked(doors = if (state == null) allClosed - position else allClosed + (position to state))
            } + listOf(
                "Frunk" to parked(frunk = state),
                "Liftgate" to parked(rear = state),
                "Tailgate" to parked(rear = state, rearKind = RearKind.TAILGATE),
            )
            for ((name, snapshot) in cases) {
                val view = reduce(fresh(snapshot))
                val word = words[state]
                if (word == null) {
                    // Closed or not reported: as if there were nothing to report, and never "All closed".
                    assertWithMessage("$name $state").that(view.status).isEqualTo(StatusLine("Locked"))
                } else {
                    assertWithMessage("$name $state").that(view.status).isEqualTo(StatusLine("Locked • $name $word", spoken = "Locked. $name $word"))
                    assertWithMessage("$name $state").that(view.status.parts).containsExactly("Locked", "$name $word").inOrder()
                    assertWithMessage("$name $state, the button").that(view.doors!!.summary).isEqualTo("$name $word")
                    assertWithMessage("$name $state, spoken").that(view.contentDescription).contains(". Locked. $name $word. Last read")
                }
            }
        }
    }

    @Test fun `several open are counted, and one not reported adds nothing`() {
        val open = ClosureState.OPEN
        val two = allClosed + (DoorPosition.FRONT_LEFT to open) + (DoorPosition.REAR_RIGHT to open)
        assertThat(statusOf(parked(doors = two))).isEqualTo(StatusLine("Locked • 2 open", spoken = "Locked. 2 open"))
        assertThat(statusOf(parked(doors = two, rear = ClosureState.CLOSING)).text).isEqualTo("Locked • 3 open")
        assertThat(statusOf(parked(DoorPosition.entries.associateWith { open }, frunk = open, rear = open)).text).isEqualTo("Locked • 6 open")
        // Open beside something not reported.
        assertThat(statusOf(parked(doors = allClosed - DoorPosition.FRONT_RIGHT, frunk = open)).text).isEqualTo("Locked • Frunk open")
        assertThat(statusOf(parked(doors = mapOf(DoorPosition.FRONT_LEFT to open), frunk = null, rear = ClosureState.UNKNOWN)).text).isEqualTo("Locked • Front left open")
        assertThat(statusOf(parked(doors = two - DoorPosition.REAR_LEFT, frunk = ClosureState.UNAVAILABLE)).text).isEqualTo("Locked • 2 open")
    }

    @Test fun `an open frunk or rear is said without any door reported, where there is still no Doors button`() {
        val frunk = reduce(fresh(parked(doors = emptyMap(), frunk = ClosureState.OPEN)))
        assertThat(frunk.status.text).isEqualTo("Locked • Frunk open")
        assertThat(frunk.doors).isNull()
        val both = reduce(fresh(parked(doors = emptyMap(), frunk = ClosureState.OPEN, rear = ClosureState.OPENING)))
        assertThat(both.status.text).isEqualTo("Locked • 2 open")
        assertThat(both.doors).isNull()
        assertThat(statusOf(parked(doors = emptyMap(), frunk = null, rear = null))).isEqualTo(StatusLine("Locked"))
    }

    @Test fun `a vehicle with no rear opening never has one in the status`() {
        // Even if a state were left behind.
        for (state in ClosureState.entries + null) {
            assertWithMessage("$state").that(statusOf(parked(rear = state, rearKind = RearKind.NONE))).isEqualTo(StatusLine("Locked"))
            assertWithMessage("$state").that(statusOf(parked(frunk = ClosureState.OPEN, rear = state, rearKind = RearKind.NONE)).text).isEqualTo("Locked • Frunk open")
        }
    }

    @Test fun `what is open goes under every lock state, and stands alone without one`() {
        fun status(lock: LockState?) = statusOf(parked(frunk = ClosureState.OPEN, lock = lock))
        assertThat(status(LockState.LOCKED).text).isEqualTo("Locked • Frunk open")
        assertThat(status(LockState.UNLOCKED).text).isEqualTo("Unlocked • Frunk open")
        assertThat(status(LockState.LOCKING).text).isEqualTo("Locking… • Frunk open")
        assertThat(status(LockState.UNLOCKING).text).isEqualTo("Unlocking… • Frunk open")
        for (none in listOf(LockState.UNKNOWN, null)) assertThat(status(none)).isEqualTo(StatusLine("Frunk open"))
        for (lock in LockState.entries - LockState.JAMMED + null) assertWithMessage("$lock").that(status(lock).warning).isFalse()
    }

    @Test fun `what is open takes the place of every charging text, and the ring still shows charging`() {
        for (charge in ChargeState.entries - ChargeState.FAULT + null) for (kw in listOf(null, 187.4)) for (minutes in listOf(null, 88)) {
            val closed = doored().copy(chargeState = charge, chargePowerKw = kw, chargeMinutesLeft = minutes)
            val state = reduce(fresh(closed.copy(frunkState = ClosureState.OPEN)))
            val where = "$charge, $kw kW, $minutes minutes"
            assertWithMessage(where).that(state.status).isEqualTo(StatusLine("Locked • Frunk open", spoken = "Locked. Frunk open"))
            assertWithMessage(where).that(state.ringCharging).isEqualTo(charge == ChargeState.CHARGING)
            assertWithMessage("$where, details").that(state.details).isEqualTo(reduce(fresh(closed)).details)
        }
        // Closed again, the charging part is back.
        assertThat(statusOf(doored().copy(chargePowerKw = 187.4, chargeMinutesLeft = 88)).text).isEqualTo("Locked • 187 kW · 5:40 PM")
    }

    @Test fun `every warning and every command reads as it does with nothing open`() {
        fun opened(s: VehicleSnapshot) = s.copy(
            doors = DoorPosition.entries.associateWith { ClosureState.OPEN }, frunkState = ClosureState.OPEN, rearState = ClosureState.OPEN,
        )
        fun assertSame(why: String, closed: VehicleData, command: CommandStatus = CommandStatus.Idle) {
            val before = reduce(closed, command)
            val after = reduce(closed.copy(snapshot = closed.snapshot?.let(::opened)), command)
            assertWithMessage(why).that(after.status).isEqualTo(before.status)
            assertWithMessage("$why, spoken").that(after.contentDescription).isEqualTo(before.contentDescription)
        }
        val charging = doored().copy(chargePowerKw = 187.4)
        val commands = VehicleAction.entries.map { CommandStatus.Pending(it, NOW) } + listOf(
            CommandStatus.NotConfirmed(VehicleAction.LOCK), CommandStatus.Rejected(VehicleAction.LOCK, "Not available now"), CommandStatus.Offline(VehicleAction.LOCK),
        )
        for (command in commands) assertSame("$command", fresh(charging), command)
        for (issue in ReadIssue.entries) assertSame("$issue", fresh(charging, issue))
        for (health in VehicleHealth.entries - VehicleHealth.OK) assertSame("$health", fresh(charging.copy(health = health)))
        for (schema in listOf(0, SUPPORTED_SCHEMA_VERSION + 1)) assertSame("schema $schema", fresh(charging.copy(schemaVersion = schema)))
        assertSame("old read", fresh(charging, age = STALE_AFTER))
        // These two share the line with the lock state or the charging part, and keep it.
        for (lock in LockState.entries + null) assertSame("charge fault, $lock", fresh(charging.copy(chargeState = ChargeState.FAULT, lockState = lock)))
        for (charge in ChargeState.entries + null) assertSame("lock jammed, $charge", fresh(charging.copy(chargeState = charge, lockState = LockState.JAMMED)))
        assertThat(statusOf(opened(charging.copy(chargeState = ChargeState.FAULT)))).isEqualTo(StatusLine("Locked · Charge fault", warning = true))
        assertThat(statusOf(opened(parked(lock = LockState.JAMMED)))).isEqualTo(StatusLine("Lock jammed", warning = true))
        // An observed result is the vehicle's own state again, with what is open.
        assertThat(reduce(fresh(opened(charging)), CommandStatus.Observed(VehicleAction.LOCK)).status.text).isEqualTo("Locked • 6 open")
    }

    // ---- The cabin temperature, in the status line while climate runs ----

    /** Parked, unplugged and closed, with climate running unless a test says otherwise. */
    private fun conditioned(
        cabin: Int? = 94,
        target: Int? = 72,
        unit: TempUnit? = TempUnit.FAHRENHEIT,
        running: Boolean? = true,
        lock: LockState? = LockState.LOCKED,
    ) = parked(lock = lock).copy(preconditioning = running, cabinTemp = cabin, targetTemp = target, tempUnit = unit)

    @Test fun `while climate runs the status says the cabin temperature and a target that differs, in either unit`() {
        val cases = listOf(
            conditioned(94, 72) to StatusLine("Locked • Cabin 94° → 72°", spoken = "Locked. Cabin 94 degrees, target 72"),
            conditioned(41, 72) to StatusLine("Locked • Cabin 41° → 72°", spoken = "Locked. Cabin 41 degrees, target 72"),
            conditioned(72, 72) to StatusLine("Locked • Cabin 72°", spoken = "Locked. Cabin 72 degrees"),
            conditioned(72, null) to StatusLine("Locked • Cabin 72°", spoken = "Locked. Cabin 72 degrees"),
            conditioned(null, 72) to StatusLine("Locked"),
            conditioned(null, null) to StatusLine("Locked"),
            conditioned(40, 22, TempUnit.CELSIUS) to StatusLine("Locked • Cabin 40° → 22°", spoken = "Locked. Cabin 40 degrees, target 22"),
            conditioned(22, 22, TempUnit.CELSIUS) to StatusLine("Locked • Cabin 22°", spoken = "Locked. Cabin 22 degrees"),
            conditioned(0, 22, TempUnit.CELSIUS) to StatusLine("Locked • Cabin 0° → 22°", spoken = "Locked. Cabin 0 degrees, target 22"),
            conditioned(1, 22, TempUnit.CELSIUS) to StatusLine("Locked • Cabin 1° → 22°", spoken = "Locked. Cabin 1 degree, target 22"),
            conditioned(-12, 22, TempUnit.CELSIUS) to StatusLine("Locked • Cabin -12° → 22°", spoken = "Locked. Cabin minus 12 degrees, target 22"),
        )
        for ((snapshot, expected) in cases) {
            val state = reduce(fresh(snapshot))
            val where = "${snapshot.cabinTemp} to ${snapshot.targetTemp} ${snapshot.tempUnit}"
            assertWithMessage(where).that(state.status).isEqualTo(expected)
            assertWithMessage("$where, spoken").that(state.contentDescription).contains(". ${expected.spoken}. Last read")
        }
    }

    @Test fun `no cabin temperature without its unit, or while climate is off or not reported`() {
        assertThat(statusOf(conditioned(unit = null))).isEqualTo(StatusLine("Locked"))
        for (running in listOf(false, null)) {
            assertWithMessage("$running").that(statusOf(conditioned(running = running))).isEqualTo(StatusLine("Locked"))
            assertWithMessage("$running, spoken").that(reduce(fresh(conditioned(running = running))).contentDescription).doesNotContain("Cabin")
        }
    }

    @Test fun `the cabin goes under every lock state, and stands alone without one`() {
        fun status(lock: LockState?) = statusOf(conditioned(lock = lock))
        assertThat(status(LockState.UNLOCKED).text).isEqualTo("Unlocked • Cabin 94° → 72°")
        assertThat(status(LockState.LOCKING).text).isEqualTo("Locking… • Cabin 94° → 72°")
        assertThat(status(LockState.UNLOCKING).text).isEqualTo("Unlocking… • Cabin 94° → 72°")
        for (none in listOf(LockState.UNKNOWN, null)) {
            assertThat(status(none)).isEqualTo(StatusLine("Cabin 94° → 72°", spoken = "Cabin 94 degrees, target 72"))
        }
    }

    @Test fun `something open goes before the cabin`() {
        assertThat(statusOf(conditioned().copy(frunkState = ClosureState.OPEN))).isEqualTo(StatusLine("Locked • Frunk open", spoken = "Locked. Frunk open"))
        assertThat(statusOf(conditioned().copy(doors = DoorPosition.entries.associateWith { ClosureState.OPEN })).text).isEqualTo("Locked • 4 open")
    }

    @Test fun `the cabin goes before every charging text, which returns when climate stops, and the ring still shows charging`() {
        for (charge in ChargeState.entries - ChargeState.FAULT + null) for (kw in listOf(null, 187.4)) for (minutes in listOf(null, 88)) {
            val running = conditioned().copy(chargeState = charge, chargePowerKw = kw, chargeMinutesLeft = minutes)
            val state = reduce(fresh(running))
            val where = "$charge, $kw kW, $minutes minutes"
            assertWithMessage(where).that(state.status.text).isEqualTo("Locked • Cabin 94° → 72°")
            assertWithMessage(where).that(state.ringCharging).isEqualTo(charge == ChargeState.CHARGING)
        }
        val charging = conditioned().copy(chargeState = ChargeState.CHARGING, chargePowerKw = 187.4, chargeMinutesLeft = 88)
        assertThat(statusOf(charging.copy(preconditioning = false)).text).isEqualTo("Locked • 187 kW · 5:40 PM")
        // Nothing to say about the cabin leaves the place to charging as well.
        assertThat(statusOf(charging.copy(cabinTemp = null)).text).isEqualTo("Locked • 187 kW · 5:40 PM")
    }

    @Test fun `every warning and every command reads as it does without a cabin temperature`() {
        fun assertSame(why: String, with: VehicleData, command: CommandStatus = CommandStatus.Idle) {
            val before = reduce(with.copy(snapshot = with.snapshot!!.copy(cabinTemp = null)), command)
            val after = reduce(with, command)
            assertWithMessage(why).that(after.status).isEqualTo(before.status)
            assertWithMessage("$why, spoken").that(after.contentDescription).isEqualTo(before.contentDescription)
        }
        val running = conditioned().copy(chargeState = ChargeState.CHARGING, chargePowerKw = 187.4)
        val commands = VehicleAction.entries.map { CommandStatus.Pending(it, NOW) } + listOf(
            CommandStatus.NotConfirmed(VehicleAction.CLIMATE_STOP), CommandStatus.Rejected(VehicleAction.CLIMATE_STOP, "Not available now"), CommandStatus.Offline(VehicleAction.CLIMATE_STOP),
        )
        for (command in commands) assertSame("$command", fresh(running), command)
        for (issue in ReadIssue.entries) assertSame("$issue", fresh(running, issue))
        for (health in VehicleHealth.entries - VehicleHealth.OK) assertSame("$health", fresh(running.copy(health = health)))
        for (schema in listOf(0, SUPPORTED_SCHEMA_VERSION + 1)) assertSame("schema $schema", fresh(running.copy(schemaVersion = schema)))
        assertSame("old read", fresh(running, age = STALE_AFTER))
        for (lock in LockState.entries + null) assertSame("charge fault, $lock", fresh(running.copy(chargeState = ChargeState.FAULT, lockState = lock)))
        for (charge in ChargeState.entries + null) assertSame("lock jammed, $charge", fresh(running.copy(chargeState = charge, lockState = LockState.JAMMED)))
    }

    @Test fun `a requested start says nothing about the cabin until climate is observed running`() {
        val off = conditioned(running = false)
        assertThat(reduce(fresh(off), CommandStatus.Pending(VehicleAction.CLIMATE_START, NOW)).status).isEqualTo(StatusLine("Starting climate…"))
        // The same once it runs but the command is still being followed.
        assertThat(reduce(fresh(conditioned()), CommandStatus.Pending(VehicleAction.CLIMATE_START, NOW)).status).isEqualTo(StatusLine("Starting climate…"))
        assertThat(reduce(fresh(off), CommandStatus.Observed(VehicleAction.CLIMATE_START)).status).isEqualTo(StatusLine("Locked"))
        assertThat(reduce(fresh(conditioned()), CommandStatus.Observed(VehicleAction.CLIMATE_START)).status.text).isEqualTo("Locked • Cabin 94° → 72°")
    }

    @Test fun `the cabin temperature changes nothing but the status line and the cabin's row in details`() {
        for (command in listOf(CommandStatus.Idle, CommandStatus.Pending(VehicleAction.CLIMATE_STOP, NOW))) for (secure in listOf(true, false)) {
            val with = reduce(fresh(conditioned()), command, secure)
            val without = reduce(fresh(conditioned(cabin = null)), command, secure)
            assertThat(restOf(with).copy(details = emptyList())).isEqualTo(restOf(without).copy(details = emptyList()))
            assertThat(with.details - without.details.toSet()).containsExactly(DetailRow("Cabin", "94°F"))
        }
    }

    @Test fun `an open door changes no control, no tile control and no action`() {
        val snapshots = listOf(r2(), r2Comfort(), r2(lock = LockState.UNLOCKED), r2(lock = null), r2().copy(rearKind = RearKind.TAILGATE))
        val commands = listOf(CommandStatus.Idle, CommandStatus.Pending(VehicleAction.LOCK, NOW), CommandStatus.NotConfirmed(VehicleAction.LOCK))
        for (snapshot in snapshots) for (command in commands) for (secure in listOf(true, false)) for (position in DoorPosition.entries) {
            val closed = reduce(fresh(snapshot.copy(doors = allClosed)), command, secure)
            val open = reduce(fresh(snapshot.copy(doors = allClosed + (position to ClosureState.OPEN))), command, secure)
            assertThat(open.controls).isEqualTo(closed.controls)
            assertThat(open.tileControls).isEqualTo(closed.tileControls)
            assertThat(restOf(open)).isEqualTo(restOf(closed))
        }
    }

    @Test fun `an open frunk or rear changes only its own control, as before, and nothing on the tile's controls`() {
        for (state in listOf(ClosureState.OPEN, ClosureState.OPENING, ClosureState.CLOSING)) {
            val closed = reduce(fresh(r2Comfort()))
            val cases = listOf(
                ControlId.FRUNK to r2Comfort().copy(frunkState = state),
                ControlId.REAR to r2Comfort().copy(rearState = state),
            )
            for ((own, snapshot) in cases) {
                val open = reduce(fresh(snapshot))
                assertWithMessage("$own $state").that(open.status.parts).hasSize(2)
                assertWithMessage("$own $state").that(open.tileControls).isEqualTo(closed.tileControls)
                assertWithMessage("$own $state").that(open.controls.filter { it.id != own }).isEqualTo(closed.controls.filter { it.id != own })
                // The same decision the control makes by itself, with no status line involved.
                val alone = ControlDecisions.all(snapshot, ViewStateReducer.gate(fresh(snapshot), CommandStatus.Idle, NOW, deviceSecure = true))
                assertWithMessage("$own $state").that(open.controls).isEqualTo(alone)
            }
        }
    }

    @Test fun `a command in flight does not change what is open`() {
        val data = fresh(doored())
        val pending = reduce(data, CommandStatus.Pending(VehicleAction.FRUNK_OPEN, NOW))
        assertThat(pending.doors).isEqualTo(reduce(data).doors)
        assertThat(pending.doors!!.summary).isEqualTo("All closed")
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
        assertThat(reduce(data, CommandStatus.Observed(VehicleAction.LOCK)).status).isEqualTo(StatusLine("Locked • Done 4:54 PM", spoken = "Locked. Charging, done at 4:54 PM"))
    }

    @Test fun `an unconfirmed command blocks further attempts`() {
        val state = reduce(fresh(r2(lock = LockState.UNLOCKED)), CommandStatus.NotConfirmed(VehicleAction.LOCK))
        assertThat(state.controls.map { it.press }.distinct()).containsExactly(Press.None)
    }
}
