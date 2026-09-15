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

Progress goes to stderr as one JSON object per line: {"event": "ready", "width", "height", "encoder", "source"},
{"event": "saved", "width", "height"}, {"event": "error", "message"}, {"event": "probe", ...}. Closing stdin
stops a stream.

The stream is two pipelines joined by a pacer. The capture pipeline turns the screen cast into NV12 frames at the
stream size, either from shared memory (compositors that offer it) or from DMA-BUF buffers imported with OpenGL
(compositors that only offer those, like niri). The pacer feeds the newest frame to the encoder pipeline at a steady
rate, repeating it while the screen is still, because such compositors only send a frame when something changes.
"""

import argparse
import json
import os
import secrets
import struct
import subprocess
import sys
import threading
import time

# Pointbridge may run on the NVIDIA GPU through PRIME offload, and these variables are inherited. They would make
# OpenGL load NVIDIA's EGL, which can't import the compositor's buffers when it draws on the integrated GPU; the
# encoders don't need them (NVENC goes through CUDA).
OFFLOAD_VARIABLES = ("__NV_PRIME_RENDER_OFFLOAD", "__NV_PRIME_RENDER_OFFLOAD_PROVIDER", "__GLX_VENDOR_LIBRARY_NAME",
                     "__VK_LAYER_NV_optimus")


def without_offload(env):
    """The environment minus PRIME offload settings (a new dict)."""
    clean = {k: v for k, v in env.items() if k not in OFFLOAD_VARIABLES}
    if "nvidia" in clean.get("__EGL_VENDOR_LIBRARY_FILENAMES", ""):
        del clean["__EGL_VENDOR_LIBRARY_FILENAMES"]
    return clean


for _name in set(os.environ) - set(without_offload(os.environ)):
    del os.environ[_name]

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


# ── Sources ───────────────────────────────────────────────────────────────


PIPELINE_FILE = "screencast-pipeline"
DRM_MOD_LINEAR = 0
DRM_MOD_INVALID = 0x00FFFFFFFFFFFFFF
INTEL = 0x01
# Single-plane Intel layouts, best first: 4-tiled, Y-tiled, Yf-tiled, X-tiled. The CCS variants (4-8, 10-15) add an
# auxiliary plane that OpenGL can't import from a screen cast.
INTEL_SINGLE_PLANE = (9, 2, 3, 1)
# PipeWire's video format names and the DRM fourcc codes GStreamer uses for DMA-BUF caps.
DRM_FOURCC = {"BGRx": "XR24", "BGRA": "AR24", "RGBx": "XB24", "RGBA": "AB24", "xRGB": "BX24", "xBGR": "RX24",
              "ARGB": "BA24", "ABGR": "RA24"}


def modifier_values(value):
    """A pw-dump modifier property (a number, or a choice {"default", "alt1", ...}) as a list without repeats."""
    if isinstance(value, dict):
        values = [v for k, v in value.items() if k != "min" and k != "max" and k != "step"]
    elif isinstance(value, list):
        values = value
    else:
        values = [value]
    out = []
    for v in values:
        if isinstance(v, int) and v not in out:
            out.append(v)
    return out


def parse_offers(dump, node):
    """What node offers, from pw-dump's JSON: [{"format": "BGRx", "modifiers": [ints] or None}] (None: shared memory)."""
    offers = []
    for obj in dump:
        if obj.get("id") != node:
            continue
        for param in (obj.get("info") or {}).get("params", {}).get("EnumFormat") or []:
            if param.get("mediaType") != "video" or param.get("mediaSubtype") != "raw":
                continue
            formats = param.get("format")
            if isinstance(formats, dict):
                formats = list(formats.values())
            elif not isinstance(formats, list):
                formats = [formats]
            mods = modifier_values(param["modifier"]) if "modifier" in param else None
            for f in formats:
                if isinstance(f, str):
                    offers.append({"format": f, "modifiers": mods})
    return offers


def offers_of(node):
    """The node's formats as the compositor offers them, or None when pw-dump can't tell."""
    try:
        out = subprocess.run(["pw-dump"], capture_output=True, text=True, timeout=5).stdout
        offers = parse_offers(json.loads(out), node)
        return offers or None
    except (OSError, ValueError, subprocess.SubprocessError):
        return None


def modifier_rank(modifier):
    """Lower is tried first; None when this modifier is never tried."""
    if modifier == DRM_MOD_INVALID:
        return None
    vendor, code = modifier >> 56, modifier & 0x00FFFFFFFFFFFFFF
    if modifier == DRM_MOD_LINEAR:
        return 10
    if vendor == INTEL:
        return INTEL_SINGLE_PLANE.index(code) if code in INTEL_SINGLE_PLANE else None
    return 20


def drm_format(fourcc, modifier):
    return fourcc if modifier == DRM_MOD_LINEAR else "%s:0x%016x" % (fourcc, modifier)


def source_candidates(offers):
    """
    The ways to read the cast, best first, as (key, kind, drm-format): shared memory when offered, then each DMA-BUF
    format and single-plane modifier. Without offers (pw-dump missing) it guesses: shared memory, then BGRx buffers in
    the common layouts.
    """
    if offers is None:
        offers = [{"format": "BGRx", "modifiers": None},
                  {"format": "BGRx", "modifiers": [0x0100000000000009, 0x0100000000000002, DRM_MOD_LINEAR]}]
    shm, dmabuf = [], []
    for offer in offers:
        if offer["modifiers"] is None:
            if not shm:
                shm.append(("shm", "shm", None))
            continue
        fourcc = DRM_FOURCC.get(offer["format"])
        if fourcc is None:
            continue
        for mod in offer["modifiers"]:
            rank = modifier_rank(mod)
            if rank is None:
                continue
            key = "dmabuf:" + drm_format(fourcc, mod)
            if all(k != key for _, k, _ in dmabuf):
                dmabuf.append((rank, key, drm_format(fourcc, mod)))
    dmabuf.sort(key=lambda c: c[0])
    return shm + [(key, "dmabuf", fmt) for _, key, fmt in dmabuf]


def read_memory(state):
    try:
        with open(os.path.join(state, PIPELINE_FILE)) as f:
            memory = json.load(f)
        return memory if isinstance(memory, dict) else {}
    except (OSError, ValueError):
        return {}


def write_memory(state, memory):
    try:
        write_private(os.path.join(state, PIPELINE_FILE), json.dumps(memory))
    except OSError:
        pass


def ordered(candidates, memory):
    """
    Candidates reordered by what happened last time: the source that last worked first; one that was being tried when
    the helper died (a crash in a driver can't be caught) last.
    """
    good = memory.get("good")
    crashed = memory.get("trying") if memory.get("trying") != good else None
    first = [c for c in candidates if c[0] == good]
    last = [c for c in candidates if c[0] == crashed]
    rest = [c for c in candidates if c[0] != good and c[0] != crashed]
    return first + rest + last


# ── Pipelines ─────────────────────────────────────────────────────────────


def element_exists(name):
    return Gst.ElementFactory.find(name) is not None


def encoder_chains(bitrate, fps):
    """Installed H.264 encoders, best first, as (name, chain from NV12 frames): the integrated GPU's VA-API encoder
    (the compositor's GPU on a laptop, so the discrete one stays asleep), NVENC, then x264 on the CPU. Each makes
    Constrained Baseline or Main without B-frames, an access unit delimiter per frame and an IDR every second."""
    gop = max(1, fps)
    chains = []
    if element_exists("vah264enc") and element_exists("vapostproc"):
        chains.append(("vah264enc", "vapostproc ! video/x-raw(memory:VAMemory),format=NV12 ! vah264enc rate-control=cbr "
                                    "bitrate=%d key-int-max=%d b-frames=0 ref-frames=1 aud=true target-usage=7 ! "
                                    "video/x-h264,profile=main" % (bitrate, gop)))
    if element_exists("nvh264enc") and element_exists("cudaupload"):
        chains.append(("nvh264enc", "cudaupload ! nvh264enc preset=p1 tune=ultra-low-latency rc-mode=cbr bitrate=%d "
                                    "gop-size=%d bframes=0 zerolatency=true aud=true" % (bitrate, gop)))
    if element_exists("x264enc"):
        chains.append(("x264enc", "x264enc tune=zerolatency speed-preset=ultrafast bitrate=%d key-int-max=%d bframes=0 "
                                  "aud=true byte-stream=true" % (bitrate, gop)))
    return chains


def encoder_chain(bitrate, fps):
    chains = encoder_chains(bitrate, fps)
    return chains[0] if chains else (None, None)


def scaled(width, height, longest):
    if width <= 0 or height <= 0:
        return 0, 0
    factor = min(1.0, float(longest) / max(width, height))
    w = int(round(width * factor)) // 2 * 2
    h = int(round(height * factor)) // 2 * 2
    return max(2, w), max(2, h)


FRAMES_SINK = "appsink name=frames emit-signals=true sync=false max-buffers=1 drop=true"


def capture_description(kind, fmt, fd, node, out_w, out_h, fps=30):
    """The capture pipeline for a source candidate, ending in NV12 frames at the stream size."""
    nv12 = "video/x-raw,format=NV12,width=%d,height=%d,pixel-aspect-ratio=1/1" % (out_w, out_h)
    if kind == "test":
        return ("videotestsrc pattern=ball is-live=true motion=sweep ! video/x-raw,format=BGRx,width=1920,height=1200,"
                "framerate=%d/1 ! videoconvert ! videoscale ! %s ! %s" % (fps, nv12, FRAMES_SINK))
    source = "pipewiresrc fd=%d path=%d do-timestamp=true" % (fd, node)
    if kind == "shm":
        return "%s always-copy=true ! videoconvert ! videoscale ! %s ! %s" % (source, nv12, FRAMES_SINK)
    return ("%s ! video/x-raw(memory:DMABuf),format=DMA_DRM,drm-format=%s ! glupload ! glcolorconvert ! glcolorscale ! "
            "video/x-raw(memory:GLMemory),format=RGBA,width=%d,height=%d,pixel-aspect-ratio=1/1 ! glcolorconvert ! "
            "video/x-raw(memory:GLMemory),format=NV12 ! gldownload ! %s ! %s" % (source, fmt, out_w, out_h, nv12, FRAMES_SINK))


def encode_description(chain, out_w, out_h, fps):
    return ("appsrc name=raw is-live=true format=time do-timestamp=false max-buffers=2 leaky-type=downstream "
            "caps=video/x-raw,format=NV12,width=%d,height=%d,pixel-aspect-ratio=1/1,framerate=%d/1 ! %s ! "
            "h264parse config-interval=-1 ! video/x-h264,stream-format=byte-stream,alignment=au ! "
            "appsink name=out emit-signals=true sync=false max-buffers=8 drop=false" % (out_w, out_h, fps, chain))


SOURCE_FAILED = 2
START_SECONDS = 8


def run_stream(kind, fmt, fd, node, width, height, args, encoders, on_first_frame=None):
    """
    Captures and encodes until stdin closes or something fails. Returns 0 when stopped, SOURCE_FAILED when the source
    failed before its first frame (the caller may try another), 1 otherwise. An encoder that fails before its first
    access unit is replaced by the next one.
    """
    out_w, out_h = scaled(width, height, args.max)
    capture = Gst.parse_launch(capture_description(kind, fmt, fd, node, out_w, out_h, args.fps))
    loop = GLib.MainLoop()
    state = {"code": 0, "frame": None, "frames": 0, "encoded": 0, "encoder": None, "pipeline": None, "src": None,
             "next": 0, "t0": None, "last_n": -1, "error": None}
    lock = threading.Lock()
    pushed = {}
    stats = {"since": time.monotonic(), "frames": 0, "units": 0, "delays": []}
    duration = Gst.SECOND // args.fps
    out = sys.stdout.buffer
    remaining = list(encoders)

    def finish(code, message=None):
        if message:
            state["error"] = message
        state["code"] = code
        loop.quit()

    def on_frame(sink):
        sample = sink.emit("pull-sample")
        with lock:
            state["frame"] = sample.get_buffer()
            state["frames"] += 1
            first = state["frames"] == 1
        if first:
            GLib.idle_add(start_encoder)
        return Gst.FlowReturn.OK

    def on_access_unit(sink):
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
        state["encoded"] += 1
        stats["units"] += 1
        if state["encoded"] == 1 and pushed:
            state["pts_offset"] = buffer.pts - min(pushed)  # some encoders shift timestamps (VA-API by 1000 hours)
        pushed_at = pushed.get(buffer.pts - state.get("pts_offset", 0))
        if pushed_at is not None:
            stats["delays"].append((time.monotonic() - pushed_at) * 1000)
        if state["encoded"] == 1:
            GLib.idle_add(lambda: emit("ready", width=width, height=height, streamWidth=out_w, streamHeight=out_h,
                                       encoder=state["encoder"], source=kind if fmt is None else "%s %s" % (kind, fmt)) and False)
            if on_first_frame:
                GLib.idle_add(lambda: on_first_frame() and False)
        return Gst.FlowReturn.OK

    def stop_encoder():
        pipeline = state["pipeline"]
        state["pipeline"] = state["src"] = None
        if pipeline is not None:
            pipeline.get_bus().remove_signal_watch()
            pipeline.set_state(Gst.State.NULL)

    def start_encoder():
        stop_encoder()
        while remaining:
            name, chain = remaining.pop(0)
            try:
                pipeline = Gst.parse_launch(encode_description(chain, out_w, out_h, args.fps))
            except GLib.Error:
                continue
            pipeline.get_by_name("out").connect("new-sample", on_access_unit)
            bus = pipeline.get_bus()
            bus.add_signal_watch()
            bus.connect("message", on_encoder_message)
            if pipeline.set_state(Gst.State.PLAYING) == Gst.StateChangeReturn.FAILURE:
                pipeline.set_state(Gst.State.NULL)
                continue
            state["pipeline"], state["src"], state["encoder"] = pipeline, pipeline.get_by_name("raw"), name
            state["encoded"] = 0
            return False
        finish(1, "No H.264 encoder could start")
        return False

    def on_encoder_message(bus, message):
        if state["pipeline"] is None or bus is not state["pipeline"].get_bus():
            return
        if message.type == Gst.MessageType.ERROR:
            err, _ = message.parse_error()
            if state["encoded"] == 0 and remaining:
                GLib.idle_add(start_encoder)
            else:
                finish(1, "Capture stopped: " + err.message)

    def on_capture_message(bus, message):
        if message.type == Gst.MessageType.ERROR:
            err, _ = message.parse_error()
            if state["frames"] == 0:
                finish(SOURCE_FAILED, err.message)
            else:
                finish(1, "Capture stopped: " + err.message)
        elif message.type == Gst.MessageType.EOS:
            finish(1, "The screen cast ended")

    def pace():
        # The newest frame at a steady rate: repeated while the screen is still, so the phone keeps a live stream.
        src = state["src"]
        with lock:
            frame = state["frame"]
        if src is None or frame is None:
            return True
        now = time.monotonic()
        if state["t0"] is None:
            state["t0"] = now
        n = int(round((now - state["t0"]) * args.fps))
        if n == state["last_n"]:
            return True
        state["last_n"] = n
        copy = frame.copy_region(Gst.BufferCopyFlags.FLAGS | Gst.BufferCopyFlags.META | Gst.BufferCopyFlags.MEMORY, 0, frame.get_size())
        copy.pts = n * duration
        copy.dts = Gst.CLOCK_TIME_NONE
        copy.duration = duration
        pushed[copy.pts] = now
        if len(pushed) > 120:
            pushed.pop(next(iter(pushed)))
        src.emit("push-buffer", copy)
        return True

    def report():
        # Every 10 s while streaming, for diagnosing a slow stream: frames from the compositor, encoded rate, delay.
        delays = stats["delays"]
        stats["delays"] = []
        now = time.monotonic()
        elapsed = max(1e-3, now - stats["since"])
        emit("stats", encoder=state["encoder"], captured=round((state["frames"] - stats["frames"]) / elapsed, 1),
             encoded=round((stats["units"]) / elapsed, 1), encodeMs=round(sorted(delays)[len(delays) // 2], 1) if delays else None)
        stats.update(since=now, frames=state["frames"], units=0)
        return True

    def on_start_timeout():
        if state["frames"] == 0:
            finish(SOURCE_FAILED, "The screen cast sent no picture")
        return False

    def on_stdin(channel, condition):
        # Pointbridge closed our stdin (or went away): stop. Anything written to stdin is ignored.
        if condition & (GLib.IOCondition.HUP | GLib.IOCondition.ERR) or not os.read(0, 4096):
            finish(0)
            return False
        return True

    capture.get_by_name("frames").connect("new-sample", on_frame)
    bus = capture.get_bus()
    bus.add_signal_watch()
    bus.connect("message", on_capture_message)
    watch = GLib.io_add_watch(GLib.IOChannel.unix_new(0), GLib.PRIORITY_DEFAULT, GLib.IOCondition.HUP | GLib.IOCondition.IN | GLib.IOCondition.ERR, on_stdin)
    timer = GLib.timeout_add(max(1, 500 // args.fps), pace)
    start_timer = GLib.timeout_add_seconds(START_SECONDS, on_start_timeout)
    stats_timer = GLib.timeout_add_seconds(10, report)
    try:
        if capture.set_state(Gst.State.PLAYING) == Gst.StateChangeReturn.FAILURE:
            return SOURCE_FAILED
        loop.run()
    finally:
        for source_id in (watch, timer, start_timer, stats_timer):
            if GLib.MainContext.default().find_source_by_id(source_id) is not None:
                GLib.source_remove(source_id)
        capture.set_state(Gst.State.NULL)
        stop_encoder()
    if state["code"] and state["error"] and state["code"] != SOURCE_FAILED:
        emit("error", message=state["error"])
    state_error[0] = state["error"]
    return state["code"]


state_error = [None]


# ── Commands ──────────────────────────────────────────────────────────────


def probe():
    Gst.init(None)
    encoder, _ = encoder_chain(6000, 30)
    info = {
        "pipewiresrc": element_exists("pipewiresrc"),
        "encoder": encoder,
        "h264parse": element_exists("h264parse"),
        "videoscale": element_exists("videoscale"),
        "gl": element_exists("glupload") and element_exists("gldownload"),
    }
    try:
        import dbus  # noqa: F401
        info["dbus"] = True
    except ImportError:
        info["dbus"] = False
    emit("probe", **info)


def stream(args):
    Gst.init(None)
    encoders = encoder_chains(args.bitrate, args.fps)
    if not encoders:
        fail("No H.264 encoder: install GStreamer's VA-API, nvcodec or x264 plugin")
    if not element_exists("h264parse"):
        fail("GStreamer's h264parse (gst-plugins-bad) isn't installed")
    if args.test:
        return run_stream("test", None, 0, 0, 1920, 1200, args, encoders)

    if not element_exists("pipewiresrc"):
        fail("GStreamer's PipeWire plugin isn't installed")
    token_path = os.path.join(args.state, TOKEN_FILE)
    try:
        portal = Portal()
    except Exception as e:
        fail("Couldn't reach the desktop portal: %s" % e)

    def open_cast():
        # A saved permission restores without a dialog; if the portal asks anyway, give up rather than leave a dialog open.
        try:
            node, width, height, new_token = portal.start(read_text(token_path), 20)
        except RuntimeError as e:
            portal.close()
            fail(str(e), 3)
        if new_token:
            write_private(token_path, new_token)
        if width and height:
            write_private(os.path.join(args.state, SIZE_FILE), "%d %d\n" % (width, height))
        return node, width, height, portal.pipewire_fd()

    node, width, height, fd = open_cast()
    gl = element_exists("glupload") and element_exists("gldownload")
    candidates = [c for c in source_candidates(offers_of(node)) if c[1] == "shm" or gl]
    memory = read_memory(args.state)
    candidates = ordered(candidates, memory)
    if not candidates:
        portal.close()
        fail("The screen cast offers no picture format Pointbridge can read" + ("" if gl else " (GStreamer's OpenGL plugin is missing)"))
    reasons = []
    try:
        for i, (key, kind, fmt) in enumerate(candidates):
            if i > 0:
                # A failed cast is stopped by the compositor: ask for a new one.
                portal.close()
                node, width, height, fd = open_cast()
            memory["trying"] = key
            write_memory(args.state, memory)

            def worked(key=key):
                memory["good"] = key
                memory.pop("trying", None)
                write_memory(args.state, memory)

            code = run_stream(kind, fmt, fd, node, width, height, args, list(encoders), worked)
            if code != SOURCE_FAILED:
                if memory.get("trying") == key:
                    memory.pop("trying", None)
                    write_memory(args.state, memory)
                return code
            memory.pop("trying", None)
            write_memory(args.state, memory)
            reasons.append("%s: %s" % (key, state_error[0]))
        emit("error", message="The screen cast couldn't be read (%s)" % "; ".join(reasons))
        return 1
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
        args.bitrate = max(500, min(20000, args.bitrate))
        sys.exit(stream(args))


if __name__ == "__main__":
    main()
