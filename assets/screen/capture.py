#!/usr/bin/env python3
"""Pointbridge screen capture for the phone (REMOTE.md, Screen).

    capture.py stream --state DIR [--max 1920] [--fps 30] [--bitrate 6000] [--test]
    capture.py setup --state DIR
    capture.py probe

stream  Restores the screen cast permission saved in DIR (never asks: without it, it fails at once), then writes
        H.264 to stdout, one access unit per frame (Annex-B, opened by an access unit delimiter, SPS/PPS before every
        IDR), each preceded by its length as 4 big-endian bytes so the reader never waits for the next frame to know
        where this one ends. --test encodes a moving test pattern instead of the screen (no portal).
setup   Asks the desktop portal for a monitor (the user picks it at the laptop), saves the permission and the
        screen size in DIR, and exits.
probe   Reports which pieces are installed.

Progress goes to stderr as one JSON object per line: {"event": "ready", "width", "height", "encoder"},
{"event": "saved", "width", "height"}, {"event": "error", "message"}, {"event": "probe", ...}. Closing stdin
stops a stream.
"""

import argparse
import json
import os
import secrets
import struct
import sys

import gi

gi.require_version("Gst", "1.0")
from gi.repository import GLib, Gst  # noqa: E402

TOKEN_FILE = "screencast-token"
SIZE_FILE = "screencast-size"
SOURCE_MONITOR = 1
CURSOR_EMBEDDED = 2
PERSIST_UNTIL_REVOKED = 2


def emit(event, **fields):
    fields["event"] = event
    sys.stderr.write(json.dumps(fields) + "\n")
    sys.stderr.flush()


def fail(message, code=1):
    emit("error", message=message)
    sys.exit(code)


def write_private(path, text):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(text)
    os.chmod(path, 0o600)


def read_text(path):
    try:
        with open(path) as f:
            return f.read().strip()
    except OSError:
        return ""


# ── Portal ────────────────────────────────────────────────────────────────


class Portal:
    """The org.freedesktop.portal.ScreenCast handshake; every call waits for its Request's Response signal."""

    def __init__(self):
        import dbus
        from dbus.mainloop.glib import DBusGMainLoop

        DBusGMainLoop(set_as_default=True)
        self.dbus = dbus
        self.bus = dbus.SessionBus()
        self.desktop = self.bus.get_object("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop")
        self.cast = dbus.Interface(self.desktop, "org.freedesktop.portal.ScreenCast")
        self.sender = self.bus.get_unique_name()[1:].replace(".", "_")
        self.session = None

    def request(self, method, args, options, timeout):
        token = "pointbridge_" + secrets.token_hex(8)
        path = "/org/freedesktop/portal/desktop/request/%s/%s" % (self.sender, token)
        loop = GLib.MainLoop()
        outcome = {}

        def on_response(code, results):
            outcome["code"] = int(code)
            outcome["results"] = results
            loop.quit()

        def on_timeout():
            outcome["timeout"] = True
            loop.quit()
            return False

        match = self.bus.add_signal_receiver(on_response, "Response", "org.freedesktop.portal.Request",
                                             "org.freedesktop.portal.Desktop", path)
        options = dict(options)
        options["handle_token"] = token
        try:
            getattr(self.cast, method)(*args, options)
            timer = GLib.timeout_add_seconds(timeout, on_timeout)
            loop.run()
            if "timeout" not in outcome:
                GLib.source_remove(timer)
        finally:
            match.remove()
        if outcome.get("timeout"):
            # Dismisses a dialog nobody is answering.
            try:
                self.dbus.Interface(self.bus.get_object("org.freedesktop.portal.Desktop", path), "org.freedesktop.portal.Request").Close()
            except Exception:
                pass
            return None
        return outcome

    def start(self, restore_token, timeout, timeout_message="The laptop is asking for screen sharing permission: set it up at the laptop"):
        """Returns (node id, width, height, new restore token), or raises RuntimeError with a message for the user."""
        dbus = self.dbus
        r = self.request("CreateSession", (), {"session_handle_token": "pointbridge_" + secrets.token_hex(8)}, 15)
        if not r or r["code"] != 0:
            raise RuntimeError("The screen sharing portal didn't open a session")
        self.session = str(r["results"]["session_handle"])
        options = {
            "types": dbus.UInt32(SOURCE_MONITOR),
            "multiple": False,
            "cursor_mode": dbus.UInt32(CURSOR_EMBEDDED),
            "persist_mode": dbus.UInt32(PERSIST_UNTIL_REVOKED),
        }
        if restore_token:
            options["restore_token"] = restore_token
        r = self.request("SelectSources", (dbus.ObjectPath(self.session),), options, 15)
        if not r or r["code"] != 0:
            raise RuntimeError("The screen sharing portal refused the request")
        r = self.request("Start", (dbus.ObjectPath(self.session), ""), {}, timeout)
        if r is None:
            raise RuntimeError(timeout_message)
        if r["code"] == 1:
            raise RuntimeError("Screen sharing was cancelled at the laptop")
        if r["code"] != 0:
            raise RuntimeError("The screen sharing portal couldn't start")
        results = r["results"]
        streams = results.get("streams") or []
        if not streams:
            raise RuntimeError("No screen was chosen")
        node, props = streams[0]
        size = props.get("size") or (0, 0)
        return int(node), int(size[0]), int(size[1]), str(results.get("restore_token", ""))

    def pipewire_fd(self):
        fd = self.cast.OpenPipeWireRemote(self.dbus.ObjectPath(self.session), {})
        return fd.take()

    def close(self):
        if not self.session:
            return
        try:
            self.dbus.Interface(self.bus.get_object("org.freedesktop.portal.Desktop", self.session), "org.freedesktop.portal.Session").Close()
        except Exception:
            pass
        self.session = None


# ── Pipeline ──────────────────────────────────────────────────────────────


def element_exists(name):
    return Gst.ElementFactory.find(name) is not None


def encoder_chain(bitrate, fps):
    gop = max(1, fps)
    if element_exists("nvh264enc") and element_exists("cudaupload"):
        # BGRx goes up as is: the GPU converts colour and encodes.
        return "nvh264enc", ("cudaupload ! nvh264enc preset=p1 tune=ultra-low-latency rc-mode=cbr bitrate=%d gop-size=%d "
                             "bframes=0 zerolatency=true aud=true" % (bitrate, gop))
    if element_exists("x264enc"):
        return "x264enc", ("videoconvert ! video/x-raw,format=I420 ! x264enc tune=zerolatency speed-preset=ultrafast "
                           "bitrate=%d key-int-max=%d bframes=0 aud=true byte-stream=true" % (bitrate, gop))
    return None, None


def scaled(width, height, longest):
    if width <= 0 or height <= 0:
        return 0, 0
    factor = min(1.0, float(longest) / max(width, height))
    w = int(round(width * factor)) // 2 * 2
    h = int(round(height * factor)) // 2 * 2
    return max(2, w), max(2, h)


def run_pipeline(source, width, height, args, encoder, chain):
    out_w, out_h = scaled(width, height, args.max)
    description = (
        "%s ! videoscale ! video/x-raw,width=%d,height=%d,pixel-aspect-ratio=1/1 ! videorate ! video/x-raw,framerate=%d/1 ! "
        "%s ! h264parse config-interval=-1 ! video/x-h264,stream-format=byte-stream,alignment=au ! "
        "appsink name=out emit-signals=true sync=false max-buffers=8 drop=false"
        % (source, out_w, out_h, args.fps, chain)
    )
    pipeline = Gst.parse_launch(description)
    loop = GLib.MainLoop()
    state = {"code": 0}

    def on_message(bus, message):
        if message.type == Gst.MessageType.ERROR:
            err, _ = message.parse_error()
            emit("error", message="Capture stopped: " + err.message)
            state["code"] = 1
            loop.quit()
        elif message.type == Gst.MessageType.EOS:
            emit("error", message="The screen cast ended")
            state["code"] = 1
            loop.quit()

    def on_stdin(channel, condition):
        # Pointbridge closed our stdin (or went away): stop. Anything written to stdin is ignored.
        if condition & (GLib.IOCondition.HUP | GLib.IOCondition.ERR) or not os.read(0, 4096):
            loop.quit()
            return False
        return True

    out = sys.stdout.buffer

    def on_sample(sink):
        sample = sink.emit("pull-sample")
        buffer = sample.get_buffer()
        ok, info = buffer.map(Gst.MapFlags.READ)
        if not ok:
            return Gst.FlowReturn.ERROR
        try:
            out.write(struct.pack(">I", info.size))
            out.write(info.data)
            out.flush()
        except (BrokenPipeError, OSError):
            GLib.idle_add(loop.quit)
            return Gst.FlowReturn.EOS
        finally:
            buffer.unmap(info)
        return Gst.FlowReturn.OK

    pipeline.get_by_name("out").connect("new-sample", on_sample)
    bus = pipeline.get_bus()
    bus.add_signal_watch()
    bus.connect("message", on_message)
    GLib.io_add_watch(GLib.IOChannel.unix_new(0), GLib.PRIORITY_DEFAULT, GLib.IOCondition.HUP | GLib.IOCondition.IN | GLib.IOCondition.ERR, on_stdin)
    if pipeline.set_state(Gst.State.PLAYING) == Gst.StateChangeReturn.FAILURE:
        fail("The capture pipeline couldn't start")
    emit("ready", width=width, height=height, streamWidth=out_w, streamHeight=out_h, encoder=encoder)
    try:
        loop.run()
    finally:
        pipeline.set_state(Gst.State.NULL)
    return state["code"]


# ── Commands ──────────────────────────────────────────────────────────────


def probe():
    Gst.init(None)
    encoder, _ = encoder_chain(6000, 30)
    info = {
        "pipewiresrc": element_exists("pipewiresrc"),
        "encoder": encoder,
        "h264parse": element_exists("h264parse"),
        "videoscale": element_exists("videoscale"),
        "videorate": element_exists("videorate"),
    }
    try:
        import dbus  # noqa: F401
        info["dbus"] = True
    except ImportError:
        info["dbus"] = False
    emit("probe", **info)


def stream(args):
    Gst.init(None)
    encoder, chain = encoder_chain(args.bitrate, args.fps)
    if encoder is None:
        fail("No H.264 encoder: install GStreamer's nvcodec or x264 plugin")
    if not element_exists("h264parse"):
        fail("GStreamer's h264parse (gst-plugins-bad) isn't installed")
    if args.test:
        width, height = 1920, 1200
        source = "videotestsrc pattern=ball is-live=true motion=sweep ! video/x-raw,format=BGRx,width=%d,height=%d,framerate=%d/1 ! timeoverlay font-desc=\"Sans 48\"" % (width, height, args.fps)
        if not element_exists("timeoverlay"):
            source = source.rsplit(" ! timeoverlay", 1)[0]
        return run_pipeline(source, width, height, args, encoder, chain)

    if not element_exists("pipewiresrc"):
        fail("GStreamer's PipeWire plugin isn't installed")
    token_path = os.path.join(args.state, TOKEN_FILE)
    token = read_text(token_path)
    if not token:
        fail("Screen sharing isn't set up: click Set up screen sharing in Pointbridge on the laptop", 3)
    try:
        portal = Portal()
    except Exception as e:
        fail("Couldn't reach the desktop portal: %s" % e)
    try:
        # A saved permission restores without a dialog; if the portal asks anyway, give up rather than leave a dialog open.
        node, width, height, new_token = portal.start(token, 20)
    except RuntimeError as e:
        portal.close()
        fail(str(e), 3)
    if new_token:
        write_private(token_path, new_token)
    if width and height:
        write_private(os.path.join(args.state, SIZE_FILE), "%d %d\n" % (width, height))
    fd = portal.pipewire_fd()
    source = "pipewiresrc fd=%d path=%d do-timestamp=true keepalive-time=500 always-copy=true ! videoconvert ! video/x-raw,format=BGRx" % (fd, node)
    try:
        return run_pipeline(source, width, height, args, encoder, chain)
    finally:
        portal.close()


def setup(args):
    os.makedirs(args.state, mode=0o700, exist_ok=True)
    try:
        portal = Portal()
    except Exception as e:
        fail("Couldn't reach the desktop portal: %s" % e)
    try:
        node, width, height, token = portal.start("", args.wait, "Nobody chose a screen in time")
    except RuntimeError as e:
        fail(str(e))
    finally:
        portal.close()
    if not token:
        fail("The desktop didn't offer to remember the permission")
    write_private(os.path.join(args.state, TOKEN_FILE), token)
    write_private(os.path.join(args.state, SIZE_FILE), "%d %d\n" % (width, height))
    emit("saved", width=width, height=height)


def main():
    parser = argparse.ArgumentParser(description="Pointbridge screen capture")
    sub = parser.add_subparsers(dest="command", required=True)
    s = sub.add_parser("stream")
    s.add_argument("--state", required=True)
    s.add_argument("--max", type=int, default=1920)
    s.add_argument("--fps", type=int, default=30)
    s.add_argument("--bitrate", type=int, default=6000)
    s.add_argument("--test", action="store_true")
    u = sub.add_parser("setup")
    u.add_argument("--state", required=True)
    u.add_argument("--wait", type=int, default=180)
    sub.add_parser("probe")
    args = parser.parse_args()
    if args.command == "probe":
        probe()
    elif args.command == "setup":
        setup(args)
    else:
        args.max = max(320, min(3840, args.max))
        args.fps = max(5, min(60, args.fps))
        sys.exit(stream(args))


if __name__ == "__main__":
    main()
