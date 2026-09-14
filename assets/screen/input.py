#!/usr/bin/env python3
"""Pointbridge remote input (REMOTE.md, Screen): virtual mouse, absolute pointer and keyboard through /dev/uinput.

Reads one command per line on stdin and injects it at once:

    m DX DY     relative pointer movement (whole units)
    a X Y       absolute pointer position, 0..65535 across the screen
    w V H       wheel in high-resolution units (120 per notch; V > 0 scrolls up, H > 0 right)
    b CODE 0|1  pointer button (BTN_LEFT 272, BTN_RIGHT 273, BTN_MIDDLE 274) released or pressed
    k CODE 0|1  key released or pressed (Linux key code)
    q           quit

On start it prints {"event": "ready", "pointer": "event12", "absolute": "event13", "keyboard": "event14"} to stderr
once the devices exist (or {"event": "error", "message"} and exits). Closing stdin removes the devices.
"""

import fcntl
import json
import os
import struct
import sys
import time

UI_SET_EVBIT = 0x40045564
UI_SET_KEYBIT = 0x40045565
UI_SET_RELBIT = 0x40045566
UI_SET_ABSBIT = 0x40045567
UI_DEV_SETUP = 0x405C5503
UI_ABS_SETUP = 0x401C5504
UI_DEV_CREATE = 0x5501
UI_DEV_DESTROY = 0x5502

EV_SYN, EV_KEY, EV_REL, EV_ABS = 0, 1, 2, 3
SYN_REPORT = 0
REL_X, REL_Y, REL_HWHEEL, REL_WHEEL, REL_WHEEL_HI_RES, REL_HWHEEL_HI_RES = 0, 1, 6, 8, 11, 12
ABS_X, ABS_Y = 0, 1
BTN_LEFT, BTN_RIGHT, BTN_MIDDLE = 0x110, 0x111, 0x112
BUTTONS = (BTN_LEFT, BTN_RIGHT, BTN_MIDDLE)
KEYS = range(1, 249)  # KEY_ESC .. KEY_MICMUTE
ABS_MAX = 65535
BUS_VIRTUAL = 0x06


def emit(event, **fields):
    fields["event"] = event
    sys.stderr.write(json.dumps(fields) + "\n")
    sys.stderr.flush()


def ui_get_sysname(fd):
    buf = bytearray(64)
    try:
        fcntl.ioctl(fd, 0x80000000 | (len(buf) << 16) | 0x552C, buf)
    except OSError:
        return ""
    name = bytes(buf).split(b"\0", 1)[0].decode()
    base = "/sys/devices/virtual/input/" + name
    try:
        for entry in os.listdir(base):
            if entry.startswith("event"):
                return entry
    except OSError:
        pass
    return ""


class Device:
    def __init__(self, name, product, setup):
        self.fd = os.open("/dev/uinput", os.O_WRONLY | os.O_NONBLOCK)
        setup(self.fd)
        fcntl.ioctl(self.fd, UI_DEV_SETUP, struct.pack("<HHHH80sI", BUS_VIRTUAL, 0x1209, product, 1, name.encode(), 0))
        fcntl.ioctl(self.fd, UI_DEV_CREATE)
        self.node = ui_get_sysname(self.fd)

    def write(self, events):
        now = time.time()
        sec, usec = int(now), int((now % 1) * 1_000_000)
        data = b"".join(struct.pack("qqHHi", sec, usec, t, c, v) for t, c, v in events)
        data += struct.pack("qqHHi", sec, usec, EV_SYN, SYN_REPORT, 0)
        os.write(self.fd, data)

    def close(self):
        try:
            fcntl.ioctl(self.fd, UI_DEV_DESTROY)
        except OSError:
            pass
        os.close(self.fd)


def relative_setup(fd):
    fcntl.ioctl(fd, UI_SET_EVBIT, EV_KEY)
    for b in BUTTONS:
        fcntl.ioctl(fd, UI_SET_KEYBIT, b)
    fcntl.ioctl(fd, UI_SET_EVBIT, EV_REL)
    for axis in (REL_X, REL_Y, REL_WHEEL, REL_HWHEEL, REL_WHEEL_HI_RES, REL_HWHEEL_HI_RES):
        fcntl.ioctl(fd, UI_SET_RELBIT, axis)


def absolute_setup(fd):
    # Axes plus mouse buttons, as a virtual machine's tablet has: a pointer that moves to absolute positions.
    fcntl.ioctl(fd, UI_SET_EVBIT, EV_KEY)
    for b in BUTTONS:
        fcntl.ioctl(fd, UI_SET_KEYBIT, b)
    fcntl.ioctl(fd, UI_SET_EVBIT, EV_ABS)
    for axis in (ABS_X, ABS_Y):
        fcntl.ioctl(fd, UI_SET_ABSBIT, axis)
        fcntl.ioctl(fd, UI_ABS_SETUP, struct.pack("<HHiiiiii", axis, 0, 0, 0, ABS_MAX, 0, 0, 0))


def keyboard_setup(fd):
    fcntl.ioctl(fd, UI_SET_EVBIT, EV_KEY)
    for k in KEYS:
        fcntl.ioctl(fd, UI_SET_KEYBIT, k)


def main():
    try:
        pointer = Device("Pointbridge phone pointer", 0x5042, relative_setup)
        absolute = Device("Pointbridge phone tablet", 0x5043, absolute_setup)
        keyboard = Device("Pointbridge phone keyboard", 0x5044, keyboard_setup)
    except OSError as e:
        emit("error", message="Can't create input devices (%s): Pointbridge needs write access to /dev/uinput" % e.strerror)
        sys.exit(1)
    devices = (pointer, absolute, keyboard)
    # The compositor needs a moment to pick new devices up; events sent before that are lost.
    time.sleep(0.35)
    emit("ready", pointer=pointer.node, absolute=absolute.node, keyboard=keyboard.node)
    wheel = [0, 0]
    held = set()
    try:
        for line in sys.stdin:
            parts = line.split()
            if not parts:
                continue
            op = parts[0]
            try:
                args = [int(p) for p in parts[1:]]
                if op == "q":
                    break
                if op == "m" and len(args) == 2:
                    pointer.write([(EV_REL, REL_X, args[0]), (EV_REL, REL_Y, args[1])])
                elif op == "a" and len(args) == 2:
                    x = max(0, min(ABS_MAX, args[0]))
                    y = max(0, min(ABS_MAX, args[1]))
                    absolute.write([(EV_ABS, ABS_X, x), (EV_ABS, ABS_Y, y)])
                elif op == "w" and len(args) == 2:
                    events = []
                    for i, (hi, lo) in enumerate(((REL_WHEEL_HI_RES, REL_WHEEL), (REL_HWHEEL_HI_RES, REL_HWHEEL))):
                        if args[i] == 0:
                            continue
                        events.append((EV_REL, hi, args[i]))
                        # Older clients read only whole notches.
                        wheel[i] += args[i]
                        notches = int(wheel[i] / 120)
                        if notches:
                            wheel[i] -= notches * 120
                            events.append((EV_REL, lo, notches))
                    if events:
                        pointer.write(events)
                elif op == "b" and len(args) == 2 and args[0] in BUTTONS:
                    pointer.write([(EV_KEY, args[0], 1 if args[1] else 0)])
                    (held.add if args[1] else held.discard)(("b", args[0]))
                elif op == "k" and len(args) == 2 and args[0] in KEYS:
                    keyboard.write([(EV_KEY, args[0], 1 if args[1] else 0)])
                    (held.add if args[1] else held.discard)(("k", args[0]))
            except (ValueError, OSError):
                continue
    finally:
        # Nothing stays pressed when the helper goes away.
        for kind, code in list(held):
            try:
                (pointer if kind == "b" else keyboard).write([(EV_KEY, code, 0)])
            except OSError:
                pass
        for d in devices:
            d.close()


if __name__ == "__main__":
    main()
