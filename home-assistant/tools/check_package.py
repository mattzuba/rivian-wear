#!/usr/bin/env python3
"""Offline check of rivian_watch.example.yaml.

Renders the snapshot sensor's templates with Jinja2 (the engine Home Assistant uses) against
made-up entity states, and checks the results. It checks that the command script decides
correctly in every case in its table and can only ever run its fourteen fixed actions, and
that a freshly installed package refuses every command.

This is a simulation of Home Assistant's template helpers, not Home Assistant. It catches
logic and syntax mistakes in the package before you load it; the real check is still
Developer Tools in your own Home Assistant.

Needs Python 3 with PyYAML and Jinja2. Reads no network and writes no files.

    python3 home-assistant/tools/check_package.py            # run the checks
    python3 home-assistant/tools/check_package.py --print    # also print two rendered examples
"""
import ast
import json
import re
import sys
from pathlib import Path

import yaml
from jinja2.sandbox import ImmutableSandboxedEnvironment

PACKAGE = Path(__file__).resolve().parent.parent / "rivian_watch.example.yaml"

COMMANDS = ["climate_start", "climate_stop", "lock", "unlock",
            "liftgate_open", "liftgate_close", "tailgate_drop", "frunk_open",
            "steering_heat_on", "steering_heat_off", "driver_seat_heat_on", "driver_seat_heat_off",
            "alarm_on", "alarm_off"]

# Exactly what the app reads. Anything else in the snapshot would be ignored by it.
ATTRIBUTES = {
    "schema_version", "vehicle_name", "vehicle_model", "rear_kind", "supported_actions", "allowed_actions",
    "battery_pct", "range_value", "range_unit", "lock_state", "rear_state", "frunk_state",
    "charge_state", "charge_limit_pct", "charge_minutes_left", "charge_power_kw", "cabin_temp",
    "target_temp", "temp_unit", "preconditioning", "steering_heat", "driver_seat_heat",
    "alarm_sounding", "software_version", "no_updates_since",
    "wifi_status", "wifi_ssid", "wifi_dbm", "wifi_mhz", "wifi_mbps", "cell_carrier", "cell_mode", "cell_dbm",
    "tire_unit", "tire_front_left", "tire_front_right", "tire_rear_left", "tire_rear_right",
    "tire_front_left_status", "tire_front_right_status", "tire_rear_left_status", "tire_rear_right_status",
    "door_front_left", "door_front_right", "door_rear_left", "door_rear_right",
}

CONNECTIVITY = ("wifi_status", "wifi_ssid", "wifi_dbm", "wifi_mhz", "wifi_mbps", "cell_carrier", "cell_mode", "cell_dbm")
POSITIONS = ("front_left", "front_right", "rear_left", "rear_right")
TIRES = ("tire_unit",) + tuple(f"tire_{p}" for p in POSITIONS) + tuple(f"tire_{p}_status" for p in POSITIONS)
DOORS = tuple(f"door_{p}" for p in POSITIONS)


def is_number(value):
    try:
        number = float(value)
    except (TypeError, ValueError):
        return False
    return number == number and number not in (float("inf"), float("-inf"))


def native(rendered):
    """Roughly what Home Assistant does with a rendered template: literals become values."""
    text = rendered.strip()
    try:
        value = ast.literal_eval(text)
    except (ValueError, SyntaxError):
        return text
    if isinstance(value, str):
        return text
    if isinstance(value, (int, float)) and not isinstance(value, bool) and not re.fullmatch(r"-?\d+(\.\d+)?", text):
        return text
    return value


class States:
    """Home Assistant's `states`: call it for a state string, index it for the entity or None."""

    def __init__(self, entities):
        self._entities = entities

    def __call__(self, entity_id):
        return self._entities.get(entity_id, ("unknown", {}))[0]

    def __getitem__(self, entity_id):
        return self._entities.get(entity_id)


# Templates are compiled once and reused: the command table renders the same few thousands of times.
ENV = ImmutableSandboxedEnvironment()
ENV.tests["number"] = is_number
_COMPILED = {}


def compiled(text):
    text = str(text)
    if text not in _COMPILED:
        _COMPILED[text] = ENV.from_string(text)
    return _COMPILED[text]


class FakeHa:
    """entities: {entity_id: state} or {entity_id: (state, {attribute: value})}.

    device: the attributes of the one device every existing entity belongs to. "name_by_user" is
    the name its owner gave it in Home Assistant, which wins over the integration's "name".
    """

    def __init__(self, entities, device=None):
        self.entities = {k: v if isinstance(v, tuple) else (v, {}) for k, v in entities.items()}
        self.device = device or {}
        self.helpers = dict(states=States(self.entities), state_attr=self.state_attr,
                            is_state=self.is_state, is_number=is_number, device_attr=self.device_attr,
                            device_name=self.device_name)

    def template(self, text, **variables):
        return native(compiled(text).render(**self.helpers, **variables))

    def states(self, entity_id):
        return self.entities.get(entity_id, ("unknown", {}))[0]

    def state_attr(self, entity_id, name):
        return self.entities.get(entity_id, ("unknown", {}))[1].get(name)

    def device_attr(self, entity_id, name):
        return self.device.get(name) if entity_id in self.entities else None

    def device_name(self, entity_id):
        return self.device_attr(entity_id, "name_by_user") or self.device_attr(entity_id, "name")

    def is_state(self, entity_id, state):
        return entity_id in self.entities and self.states(entity_id) == state

    def render(self, sensor):
        state = compiled(sensor["state"]).render(**self.helpers).strip()
        attributes = {k: self.template(v) for k, v in sensor["attributes"].items()}
        return {"entity_id": "sensor.rivian_watch_snapshot", "state": state, "attributes": attributes}


def load(text):
    return yaml.safe_load(text)


ALLOWED_LINE = 'allowed_actions: "{{ [] }}"'


def mapped(text, prefix="car", allowed=None):
    """Applies the edits the setup guide asks for: the prefix, and optionally the allowed actions."""
    if allowed is not None:
        assert text.count(ALLOWED_LINE) == 1
        text = text.replace(ALLOWED_LINE, 'allowed_actions: "{{ %r }}"' % (allowed,))
    return text.replace("CHANGE_ME", prefix)


R2_DEVICE = {"model": "R2", "name": "Juniper"}

R2_ENTITIES = {
    "binary_sensor.car_vehicle_updates": "off",
    "sensor.car_battery_state_of_charge": ("76", {"unit_of_measurement": "%"}),
    "sensor.car_estimated_vehicle_range": ("218", {"unit_of_measurement": "mi"}),
    "lock.car_closures": "locked",
    "binary_sensor.car_locked_state": "off",
    "cover.car_liftgate": "closed",
    "binary_sensor.car_liftgate": "off",
    "cover.car_front_trunk": "open",
    "binary_sensor.car_front_trunk": "on",
    "binary_sensor.car_charger_connection": "on",
    "binary_sensor.car_charging_status": "on",
    "sensor.car_charger_state": "charging_active",
    "sensor.car_battery_state_of_charge_limit": ("80", {"unit_of_measurement": "%"}),
    "sensor.car_charging_time_remaining": ("42", {"unit_of_measurement": "min"}),
    "sensor.car_cabin_temperature": ("104", {"unit_of_measurement": "°F"}),
    "climate.car_cabin_climate": ("off", {"temperature": 72}),
    "binary_sensor.car_cabin_climate_preconditioning": "off",
    "sensor.car_no_updates_since": "unknown",
    "sensor.car_charging_speed": ("11.5", {"unit_of_measurement": "kW"}),
    "switch.car_steering_wheel_heat": "off",
    "binary_sensor.car_heated_steering_wheel": "off",
    "select.car_seat_front_left_heat": "off",
    "binary_sensor.car_gear_guard_alarm": "off",
    "switch.car_alarm": "off",
    "update.car_software": ("off", {"installed_version": "2026.46.0", "latest_version": "2026.46.0"}),
    "sensor.car_wi_fi_connection_status": "connected",
    "sensor.car_wi_fi_network": "Garage",
    "sensor.car_wi_fi_signal_strength": ("-58", {"unit_of_measurement": "dBm"}),
    # Home Assistant shows this sensor in GHz unless the user changes it.
    "sensor.car_wi_fi_frequency": ("5.2", {"unit_of_measurement": "GHz"}),
    "sensor.car_wi_fi_link_speed": ("433", {"unit_of_measurement": "Mbit/s"}),
    "sensor.car_cellular_carrier": "Demo Mobile",
    "sensor.car_cellular_mode": "LTE",
    "sensor.car_cellular_signal_strength": ("-97", {"unit_of_measurement": "dBm"}),
    "sensor.car_tire_pressure_front_left": ("42.3", {"unit_of_measurement": "psi"}),
    "sensor.car_tire_pressure_front_right": ("42.0", {"unit_of_measurement": "psi"}),
    "sensor.car_tire_pressure_rear_left": ("43.1", {"unit_of_measurement": "psi"}),
    "sensor.car_tire_pressure_rear_right": ("42.8", {"unit_of_measurement": "psi"}),
    "sensor.car_tire_pressure_front_left_status": "ok",
    "sensor.car_tire_pressure_front_right_status": "ok",
    "sensor.car_tire_pressure_rear_left_status": "warning_soft",
    "sensor.car_tire_pressure_rear_right_status": "ok",
    "binary_sensor.car_tire_pressure_front_left_validity": "on",
    "binary_sensor.car_tire_pressure_front_right_validity": "on",
    "binary_sensor.car_tire_pressure_rear_left_validity": "on",
    "binary_sensor.car_tire_pressure_rear_right_validity": "on",
    "binary_sensor.car_door_front_left": "off",
    "binary_sensor.car_door_front_right": "off",
    "binary_sensor.car_door_rear_left": "off",
    "binary_sensor.car_door_rear_right": "on",
    # The locks have nearly the same names. All unlocked ("on"), so reading one by mistake would show.
    "binary_sensor.car_door_front_left_lock": "on",
    "binary_sensor.car_door_front_right_lock": "on",
    "binary_sensor.car_door_rear_left_lock": "on",
    "binary_sensor.car_door_rear_right_lock": "on",
}

R2_ACTIONS = ["climate_start", "climate_stop", "lock", "unlock", "liftgate_open", "liftgate_close", "frunk_open",
              "steering_heat_on", "steering_heat_off", "driver_seat_heat_on", "driver_seat_heat_off",
              "alarm_on", "alarm_off"]

failures = []


def check(name, actual, expected):
    if actual != expected:
        failures.append(f"{name}: expected {expected!r}, got {actual!r}")


def render(text, entities, device=R2_DEVICE):
    return FakeHa(entities, device).render(load(text)["template"][0]["sensor"][0])


def with_states(**changes):
    entities = dict(R2_ENTITIES)
    for key, value in changes.items():
        entities[key.replace("__", ".")] = value
    return entities


def walk(node):
    if isinstance(node, dict):
        for key, value in node.items():
            yield key, value
            yield from walk(value)
    elif isinstance(node, list):
        for item in node:
            yield from walk(item)


# What each command may run, and nothing else: (action, target entity, data).
FIXED_ACTIONS = {
    "climate_start": ("climate.set_hvac_mode", "climate.car_cabin_climate", {"hvac_mode": "heat_cool"}),
    "climate_stop": ("climate.set_hvac_mode", "climate.car_cabin_climate", {"hvac_mode": "off"}),
    "lock": ("lock.lock", "lock.car_closures", None),
    "unlock": ("lock.unlock", "lock.car_closures", None),
    "liftgate_open": ("cover.open_cover", "cover.car_liftgate", None),
    "liftgate_close": ("cover.close_cover", "cover.car_liftgate", None),
    "tailgate_drop": ("button.press", "button.car_drop_tailgate", None),
    "frunk_open": ("cover.open_cover", "cover.car_front_trunk", None),
    "steering_heat_on": ("switch.turn_on", "switch.car_steering_wheel_heat", None),
    "steering_heat_off": ("switch.turn_off", "switch.car_steering_wheel_heat", None),
    "driver_seat_heat_on": ("select.select_option", "select.car_seat_front_left_heat", {"option": "level_3"}),
    "driver_seat_heat_off": ("select.select_option", "select.car_seat_front_left_heat", {"option": "off"}),
    "alarm_on": ("switch.turn_on", "switch.car_alarm", None),
    "alarm_off": ("switch.turn_off", "switch.car_alarm", None),
}

# Every value the Rivian integration (2.1.0) declares for the liftgate's "next action" sensor.
LIFTGATE_NEXT_ACTIONS = [
    "sna", "open_allowed", "close_allowed", "opening", "closing", "open_not_available", "close_not_available",
    "open_not_allowed_faulted", "close_not_allowed_faulted", "open_allowed_no_power_operation",
    "close_not_allowed_no_power_operation", "obstructed_opening_close_allowed", "obstructed_closing_close_allowed",
    "lower_gate_open_close_not_allowed", "opening_pause_not_allowed", "closing_pause_not_allowed",
    "open_allowed_obstacle_detected", "open_allowed_trailer_detected", "close_allowed_obstacle_detected",
    "close_allowed_trailer_detected", "processing",
]
TAILGATE_NEXT_ACTIONS = [
    "sna", "open_allowed", "opening", "open_not_available", "open_not_allowed_faulted",
    "stuck_ajar_while_opening_open_allowed", "open_already_no_action_available", "open_allowed_confirm_vehicle_angle",
    "open_allowed_obstacle_detected", "open_allowed_trailer_detected",
]


def snapshot_entity(state="ok", **attributes):
    base = {
        "rear_kind": "liftgate", "supported_actions": list(R2_ACTIONS), "allowed_actions": list(R2_ACTIONS),
        "lock_state": "locked", "rear_state": "closed", "frunk_state": "closed", "preconditioning": False,
        "steering_heat": False, "driver_seat_heat": "off", "alarm_sounding": False,
    }
    base.update(attributes)
    return (state, base)


def command_world(snapshot=None, **changes):
    """A parked R2 with every control present and every R2 action enabled."""
    entities = {
        "sensor.rivian_watch_snapshot": snapshot or snapshot_entity(),
        "sensor.car_gear_selector": "park",
        "lock.car_closures": "locked",
        "cover.car_liftgate": "closed",
        "cover.car_front_trunk": "closed",
        "climate.car_cabin_climate": ("off", {"preset_mode": None}),
        "sensor.car_liftgate_next_action": "open_allowed",
        "switch.car_steering_wheel_heat": "off",
        "select.car_seat_front_left_heat": "off",
        "switch.car_alarm": "off",
    }
    for key, value in changes.items():
        if value is None:
            entities.pop(key.replace("__", "."), None)
        else:
            entities[key.replace("__", ".")] = value
    return entities


def run_script(script, entities, command):
    """Follows the script the way Home Assistant would. Returns (verdict, actions run, response)."""
    ha = FakeHa(entities)
    variables = {} if command is None else {"command": command}
    ran, response = [], None
    for step in script["sequence"]:
        if "variables" in step:
            for name, text in step["variables"].items():
                variables[name] = ha.template(text, **variables)
        elif "choose" in step:
            for option in step["choose"]:
                if ha.template(option["conditions"], **variables) is True:
                    ran.extend(option["sequence"])
                    break
        elif "stop" in step:
            response = variables.get(step.get("response_variable"))
            break
    return variables.get("verdict"), ran, response


def check_commands(text):
    check("commands: CHANGE_ME only inside entity IDs",
          [line for line in text.split("\n") if "CHANGE_ME" in line and not line.lstrip().startswith("#")
           and not re.search(r"\b[a-z_]+\.CHANGE_ME_[a-z_]+", line)], [])
    for word in ("toggle", "close_cover\n                target:\n                  entity_id: cover.CHANGE_ME_front_trunk",
                 "service_template", "data_template", "rest_command", "shell_command", "python_script"):
        check(f"commands: no {word.split(chr(10))[0]!r} outside comments",
              any(word in line for line in text.split("\n") if not line.lstrip().startswith("#")) if "\n" not in word else word in text, False)

    package = load(text.replace("CHANGE_ME", "car"))
    check("commands: one script", list(package["script"].keys()), ["rivian_watch_command"])
    script = package["script"]["rivian_watch_command"]
    check("commands: mode", script["mode"], "single")
    check("commands: options", script["fields"]["command"]["selector"]["select"]["options"], COMMANDS)
    check("commands: step kinds", [sorted(step.keys()) for step in script["sequence"]],
          [["variables"], ["variables"], ["choose"], ["variables"], ["response_variable", "stop"]])
    choose = script["sequence"][2]
    check("commands: no default branch", sorted(choose.keys()), ["choose"])

    # Every action in the file is one of the fourteen fixed ones, written out literally, under a
    # condition that names its own command and requires the verdict "send".
    seen = {}
    for option in choose["choose"]:
        check("commands: branch keys", sorted(option.keys()), ["conditions", "sequence"])
        match = re.fullmatch(r"\{\{ verdict == 'send' and requested == '([a-z_]+)' \}\}", option["conditions"])
        check(f"commands: branch condition {option['conditions']!r}", bool(match), True)
        if not match:
            continue
        name = match.group(1)
        check(f"commands: one step in {name}", len(option["sequence"]), 1)
        step = option["sequence"][0]
        check(f"commands: step keys in {name}", set(step.keys()) - {"action", "target", "data"}, set())
        seen[name] = (step.get("action"), (step.get("target") or {}).get("entity_id"), step.get("data"))
        check(f"commands: target keys in {name}", list((step.get("target") or {}).keys()), ["entity_id"])
        check(f"commands: nothing templated in {name}", "{" in json.dumps(step, default=str).replace('{"', "").replace('": {', ""), False)
    check("commands: branches are exactly the fourteen fixed actions", seen, FIXED_ACTIONS)
    all_actions = [value for key, value in walk(script) if key == "action"]
    check("commands: no action outside the branches", sorted(all_actions), sorted(a for a, _, _ in FIXED_ACTIONS.values()))
    check("commands: frunk can only open", [a for a, target, _ in seen.values() if target == "cover.car_front_trunk"], ["cover.open_cover"])
    check("commands: nothing acts on a binary sensor", [t for _, t, _ in seen.values() if str(t).startswith("binary_sensor.")], [])

    def verdict(command, expected, ran=None, **world):
        got, steps, response = run_script(script, command_world(**world), command)
        label = f"commands: {command!r} {sorted(world) or ''}"
        check(label + " verdict", got, expected)
        expected_steps = [] if expected != "send" else [FIXED_ACTIONS[command]]
        check(label + " actions run", [(s.get("action"), s["target"]["entity_id"], s.get("data")) for s in steps], expected_steps)
        if expected == "send":
            check(label + " response", response, {"result": "sent"})
        elif expected == "no_change":
            check(label + " response", response, {"result": "no_change"})
        else:
            check(label + " response", response, {"result": "rejected", "reason": expected.split(":")[1]})

    r1t = snapshot_entity(rear_kind="tailgate", supported_actions=["climate_start", "climate_stop", "lock", "unlock", "tailgate_drop", "frunk_open"],
                          allowed_actions=["climate_start", "climate_stop", "lock", "unlock", "tailgate_drop", "frunk_open"])
    tail_ok = {"button__car_drop_tailgate": "unknown", "sensor__car_tailgate_next_action": "open_allowed"}
    lift_close = {"sensor__car_liftgate_next_action": "close_allowed"}

    # Off by default: with nothing enabled, every command is refused and nothing runs.
    for command in COMMANDS:
        verdict(command, "rejected:not_enabled", snapshot=snapshot_entity(allowed_actions=[]))
        verdict(command, "rejected:not_enabled", snapshot=snapshot_entity(allowed_actions=None))
        verdict(command, "rejected:not_enabled", snapshot=snapshot_entity(allowed_actions="climate_start, lock, unlock"))
        verdict(command, "rejected:not_enabled", sensor__rivian_watch_snapshot=None)
    # Enabling one action enables only that one.
    for command in COMMANDS:
        if command != "unlock":
            verdict(command, "rejected:not_enabled", snapshot=snapshot_entity(allowed_actions=["unlock"]))
    verdict("unlock", "send", snapshot=snapshot_entity(allowed_actions=["unlock"]))

    # Anything outside the fixed list, whatever else is true.
    for bad in ("frunk_close", "tailgate_close", "toggle", "honk", "", None, "lock.unlock", "LOCK", "unlock; lock", "lock unlock", 7):
        got, steps, response = run_script(script, command_world(snapshot=snapshot_entity(allowed_actions=COMMANDS + ["frunk_close", "toggle", "honk"],
                                                                                 supported_actions=COMMANDS + ["frunk_close", "toggle", "honk"])), bad)
        check(f"commands: {bad!r} rejected", (got, steps, response), ("rejected:unknown_command", [], {"result": "rejected", "reason": "unknown_command"}))

    # The happy path for each R2 action, from the state it applies to.
    verdict("lock", "send", snapshot=snapshot_entity(lock_state="unlocked"))
    verdict("unlock", "send")
    verdict("climate_start", "send")
    verdict("climate_stop", "send", snapshot=snapshot_entity(preconditioning=True), climate__car_cabin_climate=("heat_cool", {"preset_mode": None}))
    verdict("liftgate_open", "send")
    verdict("liftgate_close", "send", snapshot=snapshot_entity(rear_state="open"), **lift_close)
    verdict("frunk_open", "send")
    verdict("tailgate_drop", "send", snapshot=r1t, **tail_ok)
    verdict("tailgate_drop", "send", snapshot=r1t, **dict(tail_ok, button__car_drop_tailgate="2026-12-16T15:00:00+00:00"))
    verdict("steering_heat_on", "send")
    verdict("steering_heat_off", "send", snapshot=snapshot_entity(steering_heat=True), switch__car_steering_wheel_heat="on")
    verdict("driver_seat_heat_on", "send")
    for level, raw in (("low", "level_1"), ("medium", "level_2"), ("high", "level_3")):
        verdict("driver_seat_heat_off", "send", snapshot=snapshot_entity(driver_seat_heat=level), select__car_seat_front_left_heat=raw)
    verdict("alarm_on", "send")
    verdict("alarm_off", "send", snapshot=snapshot_entity(alarm_sounding=True), switch__car_alarm="on")

    # Already there: do nothing.
    verdict("lock", "no_change")
    verdict("unlock", "no_change", snapshot=snapshot_entity(lock_state="unlocked"))
    verdict("climate_start", "no_change", snapshot=snapshot_entity(preconditioning=True), climate__car_cabin_climate=("heat_cool", {"preset_mode": None}))
    verdict("climate_stop", "no_change")
    verdict("liftgate_open", "no_change", snapshot=snapshot_entity(rear_state="open"))
    verdict("liftgate_close", "no_change")
    verdict("frunk_open", "no_change", snapshot=snapshot_entity(frunk_state="open"))
    verdict("tailgate_drop", "no_change", snapshot=(r1t[0], dict(r1t[1], rear_state="open")), **tail_ok)
    verdict("steering_heat_on", "no_change", snapshot=snapshot_entity(steering_heat=True))
    verdict("steering_heat_off", "no_change")
    for level in ("low", "medium", "high"):
        verdict("driver_seat_heat_on", "no_change", snapshot=snapshot_entity(driver_seat_heat=level))
    verdict("driver_seat_heat_off", "no_change")
    verdict("alarm_on", "no_change", snapshot=snapshot_entity(alarm_sounding=True))
    verdict("alarm_off", "no_change")

    # A liftgate moves only when the vehicle itself says exactly that it may: not with an
    # obstacle or a trailer detected, a fault, no power operation, or while already moving.
    for value in LIFTGATE_NEXT_ACTIONS + ["unknown", "unavailable", "Open_Allowed", ""]:
        verdict("liftgate_open", "send" if value == "open_allowed" else "rejected:not_ready", sensor__car_liftgate_next_action=value)
        verdict("liftgate_close", "send" if value == "close_allowed" else "rejected:not_ready",
                snapshot=snapshot_entity(rear_state="open"), sensor__car_liftgate_next_action=value)
    verdict("liftgate_open", "rejected:not_ready", sensor__car_liftgate_next_action=None)
    verdict("liftgate_close", "rejected:not_ready", snapshot=snapshot_entity(rear_state="open"), sensor__car_liftgate_next_action=None)
    # Already there is still "nothing to do", whatever the sensor says.
    verdict("liftgate_open", "no_change", snapshot=snapshot_entity(rear_state="open"), sensor__car_liftgate_next_action="sna")
    verdict("liftgate_close", "no_change", sensor__car_liftgate_next_action="sna")
    for value in TAILGATE_NEXT_ACTIONS + ["unknown", "unavailable"]:
        verdict("tailgate_drop", "send" if value == "open_allowed" else "rejected:not_ready",
                snapshot=r1t, **dict(tail_ok, sensor__car_tailgate_next_action=value))
    verdict("tailgate_drop", "rejected:not_ready", snapshot=r1t, button__car_drop_tailgate="unknown")

    # In between, unknown or unavailable: refuse rather than guess.
    for state in ("locking", "unlocking", "jammed", "unknown", "unavailable", None):
        verdict("lock", "rejected:wrong_state", snapshot=snapshot_entity(lock_state=state))
        verdict("unlock", "rejected:wrong_state", snapshot=snapshot_entity(lock_state=state))
    for state in ("opening", "closing", "unknown", "unavailable", None):
        verdict("liftgate_open", "rejected:wrong_state", snapshot=snapshot_entity(rear_state=state))
        verdict("liftgate_close", "rejected:wrong_state", snapshot=snapshot_entity(rear_state=state))
        verdict("frunk_open", "rejected:wrong_state", snapshot=snapshot_entity(frunk_state=state))
        verdict("tailgate_drop", "rejected:wrong_state", snapshot=(r1t[0], dict(r1t[1], rear_state=state)), **tail_ok)
    for value in (None, "on", "off", 1, 0):
        verdict("climate_start", "rejected:wrong_state", snapshot=snapshot_entity(preconditioning=value))
        verdict("climate_stop", "rejected:wrong_state", snapshot=snapshot_entity(preconditioning=value))
        verdict("steering_heat_on", "rejected:wrong_state", snapshot=snapshot_entity(steering_heat=value))
        verdict("steering_heat_off", "rejected:wrong_state", snapshot=snapshot_entity(steering_heat=value))
        verdict("alarm_on", "rejected:wrong_state", snapshot=snapshot_entity(alarm_sounding=value))
        verdict("alarm_off", "rejected:wrong_state", snapshot=snapshot_entity(alarm_sounding=value))
    for value in (None, "on", "level_3", "unknown", True, False, 3):
        verdict("driver_seat_heat_on", "rejected:wrong_state", snapshot=snapshot_entity(driver_seat_heat=value))
        verdict("driver_seat_heat_off", "rejected:wrong_state", snapshot=snapshot_entity(driver_seat_heat=value))

    # The vehicle-wide checks apply to every command.
    for command in R2_ACTIONS:
        for health in ("stale", "unknown", "unavailable"):
            verdict(command, "rejected:vehicle_stale", snapshot=snapshot_entity(state=health))
        for gear in ("drive", "reverse", "neutral", "unknown", "unavailable", "Park"):
            verdict(command, "rejected:not_parked", sensor__car_gear_selector=gear)
        verdict(command, "rejected:not_parked", sensor__car_gear_selector=None)
        verdict(command, "rejected:not_supported", snapshot=snapshot_entity(supported_actions=[c for c in R2_ACTIONS if c != command]))
        target = FIXED_ACTIONS[command][1].replace(".", "__", 1)
        verdict(command, "rejected:unavailable", **{target: "unavailable"})
        verdict(command, "rejected:unavailable", **{target: "unknown"})
        verdict(command, "rejected:unavailable", **{target: None})

    # Rear actions must match the vehicle's rear kind even if someone lists them.
    everything = dict(supported_actions=list(COMMANDS), allowed_actions=list(COMMANDS))
    verdict("tailgate_drop", "rejected:not_supported", snapshot=snapshot_entity(**everything), button__car_drop_tailgate="unknown")
    verdict("liftgate_open", "rejected:not_supported", snapshot=snapshot_entity(rear_kind="tailgate", **everything))
    verdict("liftgate_close", "rejected:not_supported", snapshot=snapshot_entity(rear_kind="tailgate", rear_state="open", **everything))
    for kind in ("none", None, "liftgate, tailgate"):
        for command in ("liftgate_open", "liftgate_close", "tailgate_drop"):
            verdict(command, "rejected:not_supported", snapshot=snapshot_entity(rear_kind=kind, **everything), button__car_drop_tailgate="unknown")
    verdict("tailgate_drop", "rejected:unavailable", snapshot=r1t, sensor__car_tailgate_next_action="open_allowed")  # no button

    # Climate modes this script must not disturb, in either direction.
    for command, pre in (("climate_start", False), ("climate_stop", True)):
        for preset in ("pet_comfort", "climate_hold"):
            verdict(command, "rejected:protected_mode", snapshot=snapshot_entity(preconditioning=pre),
                    climate__car_cabin_climate=("heat_cool", {"preset_mode": preset}))
        verdict(command, "rejected:protected_mode", snapshot=snapshot_entity(preconditioning=pre),
                climate__car_cabin_climate=("heat", {"preset_mode": "Defrost/Defog"}))
    verdict("climate_stop", "send", snapshot=snapshot_entity(preconditioning=True), climate__car_cabin_climate=("heat_cool", {"preset_mode": "HI"}))


def main():
    source = PACKAGE.read_text(encoding="utf-8")
    package = load(source)

    # ---- Structure ----
    check("top-level keys", sorted(package.keys()), ["script", "template"])
    sensor = package["template"][0]["sensor"][0]
    check("sensor name", sensor["name"], "Rivian watch snapshot")
    check("attribute names", set(sensor["attributes"].keys()), ATTRIBUTES)
    lowered = source.lower()
    for word in ("vin", "latitude", "longitude", "device_tracker", "zone."):
        check(f"no '{word}' key or entity", bool(re.search(rf"^\s*[^#\n]*\b{re.escape(word)}", lowered, re.M)), False)

    # ---- Untouched example: everything fails closed ----
    untouched = render(source, {})
    check("untouched state", untouched["state"], "unknown")
    attrs = untouched["attributes"]
    check("untouched supported", attrs["supported_actions"], [])
    check("untouched allowed", attrs["allowed_actions"], [])
    check("untouched schema", attrs["schema_version"], 1)
    check("untouched rear kind", attrs["rear_kind"], "none")
    for key in ("vehicle_name", "vehicle_model", "battery_pct", "range_value", "range_unit", "rear_state", "charge_limit_pct", "charge_minutes_left",
                "charge_power_kw", "cabin_temp", "temp_unit", "target_temp", "preconditioning", "steering_heat",
                "driver_seat_heat", "alarm_sounding", "software_version", "no_updates_since") + CONNECTIVITY + TIRES + DOORS:
        check(f"untouched {key}", attrs[key], None)
    for key in ("lock_state", "frunk_state", "charge_state"):
        check(f"untouched {key}", attrs[key], "unknown")

    # ---- A fully mapped R2 gives the build plan's example values ----
    r2_text = mapped(source)
    r2 = render(r2_text, R2_ENTITIES)
    check("r2 state", r2["state"], "ok")
    expected = {
        "schema_version": 1, "vehicle_name": "Juniper", "vehicle_model": "R2", "rear_kind": "liftgate", "supported_actions": R2_ACTIONS,
        "allowed_actions": [], "battery_pct": 76.0, "range_value": 218.0, "range_unit": "mi",
        "lock_state": "locked", "rear_state": "closed", "frunk_state": "open", "charge_state": "charging",
        "charge_limit_pct": 80.0, "charge_minutes_left": 42.0, "charge_power_kw": 11.5, "cabin_temp": 104.0,
        "target_temp": 72.0, "temp_unit": "°F", "preconditioning": False, "steering_heat": False,
        "driver_seat_heat": "off", "alarm_sounding": False, "software_version": "2026.46.0", "no_updates_since": None,
        "wifi_status": "connected", "wifi_ssid": "Garage", "wifi_dbm": -58.0, "wifi_mhz": 5200.0, "wifi_mbps": 433.0,
        "cell_carrier": "Demo Mobile", "cell_mode": "LTE", "cell_dbm": -97.0,
        "tire_unit": "psi", "tire_front_left": 42.3, "tire_front_right": 42.0, "tire_rear_left": 43.1, "tire_rear_right": 42.8,
        "tire_front_left_status": "ok", "tire_front_right_status": "ok", "tire_rear_left_status": "warning_soft",
        "tire_rear_right_status": "ok",
        "door_front_left": "closed", "door_front_right": "closed", "door_rear_left": "closed", "door_rear_right": "open",
    }
    for key, value in expected.items():
        check(f"r2 {key}", r2["attributes"][key], value)

    def one(key, text=r2_text, device=R2_DEVICE, **changes):
        return render(text, with_states(**changes), device)["attributes"][key]

    # ---- Name ----
    for raw, name in (("Juniper", "Juniper"), ("  Pack Mule ", "Pack Mule"), ("R2", "R2"), ("76%", "76%"),
                      # Only digits: Home Assistant makes it a number, and the app accepts that.
                      ("5551234", 5551234), (5551234, 5551234),
                      (None, None), ("", None), ("   ", ""), ("x" * 60, "x" * 32)):
        check(f"name {raw!r}", one("vehicle_name", device={"model": "R2", "name": raw}), name)
    check("name given in Home Assistant wins", one("vehicle_name", device=dict(R2_DEVICE, name_by_user="Pack Mule")), "Pack Mule")
    check("name without a device", one("vehicle_name", device={}), None)
    no_battery = {k: v for k, v in R2_ENTITIES.items() if k != "sensor.car_battery_state_of_charge"}
    check("name without the entity", render(r2_text, no_battery)["attributes"]["vehicle_name"], None)
    # Deleting the lines, as the comment above them offers, leaves a package that works as before.
    without_name = re.sub(r"          vehicle_name: >-\n(            .*\n)+", "", r2_text)
    check("name lines deleted", render(without_name, R2_ENTITIES)["attributes"],
          {k: v for k, v in r2["attributes"].items() if k != "vehicle_name"})

    # ---- Model, and what follows from it ----
    for raw, model, kind in (("R2", "R2", "liftgate"), ("R1S", "R1S", "liftgate"), ("R1T", "R1T", "tailgate"),
                             ("r1t", "R1T", "tailgate"), ("Rivian R1S Gen 2", "R1S", "liftgate"),
                             ("R3", None, "none"), ("", None, "none"), (None, None, "none"), (2, None, "none")):
        check(f"model {raw!r}", one("vehicle_model", device={"model": raw}), model)
        check(f"rear kind {raw!r}", one("rear_kind", device={"model": raw}), kind)
    check("no device", (one("vehicle_model", device={}), one("rear_kind", device={}), one("rear_state", device={})), (None, "none", None))
    check("unknown model has no rear state", one("rear_state", device={"model": "R3"}), None)
    check("software version", one("software_version"), "2026.46.0")
    # It follows the update entity, not the device record, which is only written at start-up.
    check("software version ignores the device record", one("software_version", device={"model": "R2", "sw_version": "old"}), "2026.46.0")
    check("software version is the installed one", one("software_version", update__car_software=(
        "on", {"installed_version": "2026.46.0", "latest_version": "2026.50.1"})), "2026.46.0")
    for name, entity in (("no attribute", ("off", {})), ("empty", ("off", {"installed_version": ""})),
                         ("unavailable", ("unavailable", {}))):
        check(f"software version {name}", one("software_version", update__car_software=entity), None)
    no_update = dict(R2_ENTITIES)
    del no_update["update.car_software"]
    check("software version without the entity", render(r2_text, no_update)["attributes"]["software_version"], None)
    check("software version capped", one("software_version", update__car_software=("off", {"installed_version": "x" * 40})), "x" * 24)

    # ---- Health ----
    check("stale", render(r2_text, with_states(binary_sensor__car_vehicle_updates="on"))["state"], "stale")
    check("health unavailable", render(r2_text, with_states(binary_sensor__car_vehicle_updates="unavailable"))["state"], "unknown")

    # ---- Numbers: zero stays zero, unavailable is never a number ----
    check("zero battery", one("battery_pct", sensor__car_battery_state_of_charge="0"), 0.0)
    check("battery unavailable", one("battery_pct", sensor__car_battery_state_of_charge="unavailable"), None)
    check("range km", one("range_unit", sensor__car_estimated_vehicle_range=("351", {"unit_of_measurement": "km"})), "km")
    check("range odd unit", one("range_unit", sensor__car_estimated_vehicle_range=("351", {"unit_of_measurement": "m"})), None)

    # ---- Lock: polarity, conflict, and the lock entity being unavailable while driving ----
    check("unlocked", one("lock_state", lock__car_closures="unlocked", binary_sensor__car_locked_state="on"), "unlocked")
    check("lock conflict a", one("lock_state", lock__car_closures="locked", binary_sensor__car_locked_state="on"), "unknown")
    check("lock conflict b", one("lock_state", lock__car_closures="unlocked", binary_sensor__car_locked_state="off"), "unknown")
    check("locking", one("lock_state", lock__car_closures="locking"), "locking")
    check("jammed", one("lock_state", lock__car_closures="jammed"), "jammed")
    check("lock entity unavailable", one("lock_state", lock__car_closures="unavailable", binary_sensor__car_locked_state="on"), "unlocked")
    check("both unavailable", one("lock_state", lock__car_closures="unavailable", binary_sensor__car_locked_state="unavailable"), "unknown")
    check("lock only", one("lock_state", binary_sensor__car_locked_state="unavailable"), "locked")

    # ---- Closures ----
    check("liftgate opening", one("rear_state", cover__car_liftgate="opening"), "opening")
    check("liftgate conflict", one("rear_state", cover__car_liftgate="closed", binary_sensor__car_liftgate="on"), "unknown")
    check("liftgate cover unavailable", one("rear_state", cover__car_liftgate="unavailable"), "closed")
    check("liftgate all unavailable", one("rear_state", cover__car_liftgate="unavailable", binary_sensor__car_liftgate="unavailable"), "unavailable")
    check("frunk closed", one("frunk_state", cover__car_front_trunk="closed", binary_sensor__car_front_trunk="off"), "closed")
    check("frunk conflict", one("frunk_state", cover__car_front_trunk="closed"), "unknown")

    r1t = {"model": "R1T"}
    check("tailgate closed", one("rear_state", device=r1t, binary_sensor__car_tailgate="off"), "closed")
    check("tailgate open", one("rear_state", device=r1t, binary_sensor__car_tailgate="on"), "open")
    check("tailgate unavailable", one("rear_state", device=r1t, binary_sensor__car_tailgate="unavailable"), "unavailable")
    check("tailgate missing", one("rear_state", device=r1t), "unknown")
    # A truck never reads the liftgate entities, even if they exist.
    check("tailgate ignores liftgate", one("rear_state", device=r1t, cover__car_liftgate="open", binary_sensor__car_liftgate="on"), "unknown")
    check("r1s liftgate", one("rear_state", device={"model": "R1S"}, cover__car_liftgate="open", binary_sensor__car_liftgate="on"), "open")

    # ---- Charging ----
    def charge(plug, state):
        return one("charge_state", binary_sensor__car_charger_connection=plug, sensor__car_charger_state=state)

    check("unplugged", charge("off", "charging_ready"), "unplugged")
    check("plug unknown", charge("unavailable", "charging_active"), "unknown")
    check("connecting", charge("on", "charging_connecting"), "charging")
    check("smart charging", charge("on", "smart_charging_active"), "charging")
    check("complete", charge("on", "charging_complete"), "complete")
    for fault in ("charging_vehicle_error", "charging_station_error", "charging_tls_error_unknown_charger",
                  "charging_error_incompatible_charger", "charging_payment_error"):
        check(fault, charge("on", fault), "fault")
    for idle in ("charging_ready", "charging_scheduled", "charging_stopped_by_user", "waiting_on_charger", "smart_charging_paused"):
        check(idle, charge("on", idle), "plugged_idle")
    check("charger state unavailable", charge("on", "unavailable"), "unknown")

    check("minutes hidden when not charging", one("charge_minutes_left", binary_sensor__car_charging_status="off"), None)
    check("minutes in hours", one("charge_minutes_left", sensor__car_charging_time_remaining=("1.5", {"unit_of_measurement": "h"})), 90.0)
    check("minutes odd unit", one("charge_minutes_left", sensor__car_charging_time_remaining=("42", {"unit_of_measurement": "s"})), None)
    check("minutes zero", one("charge_minutes_left", sensor__car_charging_time_remaining=("0", {"unit_of_measurement": "min"})), None)

    def power(value, unit, charging="on"):
        return one("charge_power_kw", sensor__car_charging_speed=(value, {"unit_of_measurement": unit}), binary_sensor__car_charging_status=charging)

    check("power kW", power("187.44", "kW"), 187.4)
    check("power W", power("7200", "W"), 7.2)
    check("power zero", power("0", "kW"), 0.0)
    check("power odd unit", power("11", "mph"), None)
    check("power negative", power("-1", "kW"), None)
    check("power unavailable", power("unavailable", "kW"), None)
    check("power hidden when not charging", power("11.5", "kW", charging="off"), None)

    # ---- Heat and alarm ----
    def wheel(switch, sensor):
        return one("steering_heat", switch__car_steering_wheel_heat=switch, binary_sensor__car_heated_steering_wheel=sensor)

    check("wheel on", wheel("on", "on"), True)
    check("wheel off", wheel("off", "off"), False)
    check("wheel conflict a", wheel("on", "off"), None)
    check("wheel conflict b", wheel("off", "on"), None)
    check("wheel switch only", wheel("on", "unavailable"), True)
    check("wheel sensor only", wheel("unavailable", "on"), True)
    check("wheel neither", wheel("unavailable", "unknown"), None)
    for raw, level in (("off", "off"), ("level_1", "low"), ("level_2", "medium"), ("level_3", "high"),
                       ("on", None), ("unknown", None), ("unavailable", None), ("level_4", None)):
        check(f"seat {raw}", one("driver_seat_heat", select__car_seat_front_left_heat=raw), level)
    check("alarm sounding", one("alarm_sounding", binary_sensor__car_gear_guard_alarm="on"), True)
    check("alarm unknown", one("alarm_sounding", binary_sensor__car_gear_guard_alarm="unavailable"), None)

    # ---- Connectivity: optional sensors the integration ships disabled ----
    # A sensor that is not enabled does not exist: every field is then "not reported".
    without = {k: v for k, v in R2_ENTITIES.items() if "wi_fi" not in k and "cellular" not in k}
    disabled = render(r2_text, without)["attributes"]
    for key in CONNECTIVITY:
        check(f"connectivity sensors not enabled: {key}", disabled[key], None)
    check("connectivity sensors not enabled: the rest is unchanged", disabled["battery_pct"], 76.0)
    for status in ("not_connected", "connected", "scanning", "connecting", "disconnecting", "connection_failed", "disabled", "scan_failure"):
        check(f"wifi status {status}", one("wifi_status", sensor__car_wi_fi_connection_status=status), status)
    for status in ("unknown", "unavailable", "Connected", "on", ""):
        check(f"wifi status {status!r}", one("wifi_status", sensor__car_wi_fi_connection_status=status), None)
    # Frequency and link speed are read in whichever unit Home Assistant shows them.
    for raw, unit, mhz in (("5.2", "GHz", 5200.0), ("2.437", "GHz", 2437.0), ("5200", "MHz", 5200.0), ("2412", "MHz", 2412.0),
                           ("6.115", "GHz", 6115.0), ("5200000", "kHz", 5200.0),
                           # Not a Wi-Fi frequency, an unknown unit, or no unit at all: not reported.
                           ("0", "GHz", None), ("5", "MHz", None), ("5200", "GHz", None), ("5.2", "THz", None),
                           ("5200", None, None), ("unknown", "GHz", None), ("unavailable", "GHz", None)):
        state = (raw, {"unit_of_measurement": unit} if unit else {})
        check(f"wifi_mhz {raw} {unit}", one("wifi_mhz", sensor__car_wi_fi_frequency=state), mhz)
    for raw, unit, mbps in (("433", "Mbit/s", 433.0), ("0.866", "Gbit/s", 866.0), ("72200", "kbit/s", 72.0), ("86.7", "Mbit/s", 87.0),
                            ("0", "Mbit/s", None), ("-1", "Mbit/s", None), ("433", "MB/s", None), ("433", None, None),
                            ("unknown", "Mbit/s", None), ("unavailable", "Mbit/s", None)):
        state = (raw, {"unit_of_measurement": unit} if unit else {})
        check(f"wifi_mbps {raw} {unit}", one("wifi_mbps", sensor__car_wi_fi_link_speed=state), mbps)
    for field, entity in (("wifi_dbm", "sensor__car_wi_fi_signal_strength"), ("cell_dbm", "sensor__car_cellular_signal_strength")):
        check(f"{field} rounds", one(field, **{entity: "-61.4"}), -61.0)
        # The integration reports "no reading" as unknown; zero and positive are not signal strengths.
        for raw in ("unknown", "unavailable", "0", "12", "-255", "strong"):
            check(f"{field} {raw!r}", one(field, **{entity: raw}), None)
    for field, entity, cap in (("wifi_ssid", "sensor__car_wi_fi_network", 32), ("cell_carrier", "sensor__car_cellular_carrier", 24),
                               ("cell_mode", "sensor__car_cellular_mode", 24)):
        for raw in ("unknown", "unavailable", ""):
            check(f"{field} {raw!r}", one(field, **{entity: raw}), None)
        check(f"{field} capped", one(field, **{entity: "x" * 60}), "x" * cap)

    # ---- Tires ----
    def pressures(front_left, front_right, rear_left, rear_right, **changes):
        """The five pressure fields, from a (state, unit) for each tire. None leaves a sensor out."""
        entities = with_states(**changes)
        for position, reading in zip(POSITIONS, (front_left, front_right, rear_left, rear_right)):
            entity = f"sensor.car_tire_pressure_{position}"
            if reading is None:
                del entities[entity]
            else:
                state, unit = reading
                entities[entity] = (state, {"unit_of_measurement": unit} if unit else {})
        rendered = render(r2_text, entities)["attributes"]
        return tuple(rendered[key] for key in TIRES[:5])

    psi = ("42", "psi")
    for unit, state, value in (("psi", "42.3", 42.3), ("bar", "2.9", 2.9), ("kPa", "290", 290.0)):
        check(f"tires in {unit}", pressures(*[(state, unit)] * 4), (unit,) + (value,) * 4)
    # A unit the app does not know, or none at all: a figure alone says nothing.
    for unit in ("mmHg", "PSI", "kpa", "Pa", "", None):
        check(f"tires in {unit!r}", pressures(*[("42", unit)] * 4), (None,) * 5)
    # The first tire with a known unit decides, and a figure in any other is left out.
    check("tires in mixed units", pressures(psi, ("2.9", "bar"), psi, ("290", "kPa")), ("psi", 42.0, None, 42.0, None))
    check("tires, first in bar", pressures(("2.9", "bar"), psi, psi, ("3.0", "bar")), ("bar", 2.9, None, None, 3.0))
    check("tires, first without a unit", pressures(("42", None), psi, psi, psi), ("psi", None, 42.0, 42.0, 42.0))
    check("tires, first in an unknown unit", pressures(("42", "mmHg"), psi, psi, psi), ("psi", None, 42.0, 42.0, 42.0))
    check("tires, first missing", pressures(None, psi, psi, psi), ("psi", None, 42.0, 42.0, 42.0))
    check("tires, only the last", pressures(None, None, None, psi), ("psi", None, None, None, 42.0))
    # The unit can outlive the reading, as it does on a sensor that is unavailable.
    for raw in ("unknown", "unavailable", "", "flat", "nan", "inf"):
        check(f"tire pressure {raw!r}", pressures((raw, "psi"), psi, psi, psi), ("psi", None, 42.0, 42.0, 42.0))
        check(f"tire pressure {raw!r} everywhere", pressures(*[(raw, "psi")] * 4), ("psi", None, None, None, None))
    # The limits are 0 and 6 bar. Zero is a reading.
    for unit, inside, outside in (("psi", "87.1", "87.2"), ("bar", "6.0", "6.01"), ("kPa", "600", "600.5")):
        check(f"tire limits in {unit}", pressures(("0", unit), (inside, unit), (outside, unit), ("-0.1", unit)),
              (unit, 0.0, float(inside), None, None))

    for position in POSITIONS:
        status_entity, validity = f"sensor__car_tire_pressure_{position}_status", f"binary_sensor__car_tire_pressure_{position}_validity"
        field = f"tire_{position}_status"
        others = {key: r2["attributes"][key] for key in TIRES if key != field}
        for status in ("ok", "warning_soft", "warning_hard", "warning_puncture"):
            check(f"{field} {status}", one(field, **{status_entity: status}), status)
            # The validity sensor says whether the reading is live, not whether to believe it:
            # it is "on" on a parked vehicle, and must never hide a status, least of all a warning.
            for state in ("on", "off", "unknown", "unavailable"):
                changed = render(r2_text, with_states(**{status_entity: status, validity: state}))["attributes"]
                check(f"{field} {status}, validity {state}", changed[field], status)
                check(f"{field} {status}, validity {state}: the rest", {key: changed[key] for key in others}, others)
            no_validity = with_states(**{status_entity: status})
            del no_validity[validity.replace("__", ".")]
            check(f"{field} {status}, no validity sensor", render(r2_text, no_validity)["attributes"][field], status)
        for status in ("unknown", "unavailable", "", "OK", "low", "warning", "warning_unheard_of"):
            check(f"{field} {status!r}", one(field, **{status_entity: status}), None)
    # A status needs no pressure.
    check("tire status without pressures", render(r2_text, {k: v for k, v in R2_ENTITIES.items() if not re.fullmatch(
        r"sensor\.car_tire_pressure_(front|rear)_(left|right)", k)})["attributes"]["tire_rear_left_status"], "warning_soft")

    without_tires = render(r2_text, {k: v for k, v in R2_ENTITIES.items() if "tire_pressure" not in k})
    check("no tire sensors", {k: without_tires["attributes"][k] for k in TIRES}, dict.fromkeys(TIRES))
    check("no tire sensors: nothing else changes", (without_tires["state"], {k: v for k, v in without_tires["attributes"].items() if k not in TIRES}),
          (r2["state"], {k: v for k, v in r2["attributes"].items() if k not in TIRES}))

    # ---- Doors ----
    door_ids = {f"door_{p}": f"binary_sensor.car_door_{p}" for p in POSITIONS}
    for field, entity in door_ids.items():
        others = {key: value for key, value in r2["attributes"].items() if key != field}
        for raw, value in (("on", "open"), ("off", "closed"), ("unknown", None), ("unavailable", None), ("", None),
                           ("open", None), ("closed", None), ("On", None), (None, None)):
            entities = dict(R2_ENTITIES)
            if raw is None:
                del entities[entity]
            else:
                entities[entity] = raw
            changed = render(r2_text, entities)["attributes"]
            check(f"{field} {raw!r}", changed[field], value)
            # Each follows its own sensor and no other, and nothing else follows it.
            check(f"{field} {raw!r}: the rest", {key: changed[key] for key in others}, others)
        for raw in ("on", "off", "unavailable"):
            check(f"{field}, lock {raw}", render(r2_text, with_states(**{f"{entity}_lock".replace(".", "__"): raw}))["attributes"], r2["attributes"])

    without_doors = render(r2_text, {k: v for k, v in R2_ENTITIES.items() if k not in door_ids.values()})
    check("no door sensors", {k: without_doors["attributes"][k] for k in DOORS}, dict.fromkeys(DOORS))
    check("no door sensors: nothing else changes", (without_doors["state"], {k: v for k, v in without_doors["attributes"].items() if k not in DOORS}),
          (r2["state"], {k: v for k, v in r2["attributes"].items() if k not in DOORS}))

    # ---- Cabin ----
    check("target LO", one("target_temp", climate__car_cabin_climate=("off", {"temperature": 0})), None)
    check("target HI", one("target_temp", climate__car_cabin_climate=("off", {"temperature": 146})), None)
    check("target missing", one("target_temp", climate__car_cabin_climate="unavailable"), None)
    check("preconditioning on", one("preconditioning", binary_sensor__car_cabin_climate_preconditioning="on"), True)
    check("preconditioning unknown", one("preconditioning", binary_sensor__car_cabin_climate_preconditioning="unavailable"), None)
    check("no updates since", one("no_updates_since", sensor__car_no_updates_since="2026-12-16T15:00:00+00:00"),
          "2026-12-16T15:00:00+00:00")

    # ---- Supported actions are worked out from the model and from which entities exist ----
    def supported(device=R2_DEVICE, **changes):
        entities = dict(R2_ENTITIES)
        for key, value in changes.items():
            if value is None:
                entities.pop(key.replace("__", "."), None)
            else:
                entities[key.replace("__", ".")] = value
        return render(r2_text, entities, device)["attributes"]["supported_actions"]

    check("supported: r2", supported(), R2_ACTIONS)
    # Each control entity brings exactly its own actions, and nothing else changes.
    for entity, actions in (("climate.car_cabin_climate", ["climate_start", "climate_stop"]),
                            ("lock.car_closures", ["lock", "unlock"]),
                            ("cover.car_liftgate", ["liftgate_open", "liftgate_close"]),
                            ("cover.car_front_trunk", ["frunk_open"]),
                            ("switch.car_steering_wheel_heat", ["steering_heat_on", "steering_heat_off"]),
                            ("select.car_seat_front_left_heat", ["driver_seat_heat_on", "driver_seat_heat_off"]),
                            ("switch.car_alarm", ["alarm_on", "alarm_off"])):
        key = entity.replace(".", "__", 1)
        check(f"supported: without {entity}", supported(**{key: None}), [a for a in R2_ACTIONS if a not in actions])
        # An entity that exists but is unavailable is still a capability; the script refuses it at the time.
        check(f"supported: {entity} unavailable", supported(**{key: "unavailable"}), R2_ACTIONS)
    # The rear action follows the model, whatever entities exist.
    button = {"button__car_drop_tailgate": "unknown"}
    no_rear = [a for a in R2_ACTIONS if not a.startswith("liftgate")]
    check("supported: r2 never drops a tailgate", supported(**button), R2_ACTIONS)
    check("supported: r1s", supported(device={"model": "R1S"}, **button), R2_ACTIONS)
    r1t_supported = supported(device={"model": "R1T"}, **button)
    check("supported: r1t", r1t_supported, no_rear[:4] + ["tailgate_drop"] + no_rear[4:])
    check("supported: r1t without the button", supported(device={"model": "R1T"}), no_rear)
    for model in ("R3", "", None):
        check(f"supported: model {model!r} has no rear action", supported(device={"model": model}, **button), no_rear)
    check("supported: no device", supported(device={}, **button), no_rear)
    check("supported: only fixed names", [a for a in r1t_supported + supported() if a not in COMMANDS], [])
    check("supported: nothing is allowed by it", render(r2_text, R2_ENTITIES)["attributes"]["allowed_actions"], [])

    # ---- The script, and the whole file together ----
    check_commands(source)

    def installed(text, command, device=R2_DEVICE, **extra):
        """The package as installed: the script reads the snapshot the same file renders."""
        loaded = load(text)
        entities = dict(R2_ENTITIES, **{"sensor.car_gear_selector": "park", "sensor.car_liftgate_next_action": "open_allowed"})
        entities.update(extra)
        ha = FakeHa(entities, device)
        snapshot = ha.render(loaded["template"][0]["sensor"][0])
        entities["sensor.rivian_watch_snapshot"] = (snapshot["state"], snapshot["attributes"])
        verdict, steps, response = run_script(loaded["script"]["rivian_watch_command"], entities, command)
        return verdict, [(s.get("action"), s["target"]["entity_id"], s.get("data")) for s in steps], response

    # A fresh install, with only the prefix filled in, refuses everything and runs nothing.
    for command in COMMANDS:
        check(f"installed, nothing allowed: {command}", installed(r2_text, command),
              ("rejected:not_enabled", [], {"result": "rejected", "reason": "not_enabled"}))
        check(f"untouched file: {command}", installed(source, command),
              ("rejected:not_enabled", [], {"result": "rejected", "reason": "not_enabled"}))
    # Allowing actions is the only edit needed for them to work.
    r2_allowed = mapped(source, allowed=R2_ACTIONS)
    check("installed, allowed: unlock", installed(r2_allowed, "unlock"),
          ("send", [FIXED_ACTIONS["unlock"]], {"result": "sent"}))
    check("installed, allowed: lock when locked", installed(r2_allowed, "lock"), ("no_change", [], {"result": "no_change"}))
    check("installed, allowed: liftgate", installed(r2_allowed, "liftgate_open"),
          ("send", [FIXED_ACTIONS["liftgate_open"]], {"result": "sent"}))
    check("installed, allowed: tailgate not listed", installed(r2_allowed, "tailgate_drop")[0], "rejected:not_enabled")
    # Allowing something the vehicle does not have still sends nothing.
    everything = mapped(source, allowed=COMMANDS)
    check("installed, all allowed: tailgate on an r2",
          installed(everything, "tailgate_drop", **{"button.car_drop_tailgate": "unknown", "sensor.car_tailgate_next_action": "open_allowed"}),
          ("rejected:not_supported", [], {"result": "rejected", "reason": "not_supported"}))
    no_alarm = {k: v for k, v in R2_ENTITIES.items() if k != "switch.car_alarm"}
    check("supported: allowed but missing entity", render(everything, no_alarm)["attributes"]["supported_actions"],
          [a for a in R2_ACTIONS if not a.startswith("alarm")])

    if "--print" in sys.argv:
        print(json.dumps(untouched, ensure_ascii=False))
        print(json.dumps(r2, ensure_ascii=False))

    if failures:
        print(f"{len(failures)} check(s) failed:")
        for failure in failures:
            print("  " + failure)
        return 1
    print("Package checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
