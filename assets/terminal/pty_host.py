#!/usr/bin/env python3
"""Pointbridge terminal helper (NATIVE.md, Terminals): runs a program in a pseudo-terminal for Pointbridge.

    pty_host.py --socket PATH [--registry FILE] COLS ROWS CWD -- PROGRAM [ARGS...]

The helper detaches. It binds PATH, forks into its own session, starts PROGRAM there in a pseudo-terminal
(sized COLS x ROWS, in CWD) and exits 0 in the foreground, so the caller gets a status back at once and the
program outlives it. The program ends only when it exits itself or when a client asks for a hang-up: losing
the socket does not end it, so quitting Pointbridge leaves the shells running and the next start reattaches.

Both directions carry framed messages: one type byte, a big-endian 32-bit payload length, the payload.

    client -> helper    d BYTES          type BYTES into the terminal
                        r COLS ROWS      resize (two big-endian 16-bit numbers); the program gets SIGWINCH
                        k SIGNAL         send a signal (one byte) to the terminal's foreground process group
                        q                hang up: SIGHUP to the program's group, SIGKILL two seconds later

    helper -> client    i JSON           on connect: shell, cwd, name, program, cols, rows, created, replay
                        o BYTES          terminal output (the replay first, then live output)
                        x TEXT           "exit:N" or "signal:N" once the program has gone

A connecting client is sent the last REPLAY_BYTES of output first, so a restarted Pointbridge can redraw the
screen. One client at a time: a new connection replaces the old one, which is how it takes the session back.
While nobody is attached the program keeps running and its output keeps filling the replay buffer.

FILE is a JSON registry entry (id, pid, shell, socket, cwd, name, program, cols, rows, created) that
Pointbridge scans at startup; the helper deletes it, and the socket, once the program has gone and its status
has reached a client (or EXIT_LINGER seconds later, when nobody comes for it).
POINTBRIDGE_TERMINAL_LOG names a file for the detached helper's own errors (stderr is /dev/null without it).
"""

import errno
import fcntl
import json
import os
import select
import signal
import socket
import struct
import sys
import termios
import time

HANGUP_GRACE = 2.0
REPLAY_BYTES = 256 * 1024
EXIT_LINGER = 5.0


def set_size(fd, cols, rows):
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", max(1, rows), max(1, cols), 0, 0))


def frame(kind, payload=b""):
    return kind + struct.pack(">I", len(payload)) + payload


def parse_args(argv):
    """-> (socket path, registry file, cols, rows, cwd, program argv). Raises ValueError when malformed."""
    socket_path = registry = None
    rest = []
    i = 1
    while i < len(argv):
        if argv[i] == "--socket":
            socket_path = argv[i + 1]
            i += 2
        elif argv[i] == "--registry":
            registry = argv[i + 1]
            i += 2
        else:
            rest.append(argv[i])
            i += 1
    split = rest.index("--")
    cols, rows, cwd = int(rest[0]), int(rest[1]), rest[2]
    program = rest[split + 1:]
    if not program or socket_path is None:
        raise ValueError("no program, or no socket")
    return socket_path, registry, cols, rows, cwd, program


def main():
    try:
        socket_path, registry, cols, rows, cwd, program = parse_args(sys.argv)
    except (ValueError, IndexError):
        sys.stderr.write("usage: pty_host.py --socket PATH [--registry FILE] COLS ROWS CWD -- PROGRAM [ARGS...]\n")
        return 2

    # Bound in the foreground, so a socket Pointbridge can't use is an error it sees straight away.
    listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    directory = os.path.dirname(socket_path)
    if directory:
        os.makedirs(directory, exist_ok=True)
    try:
        os.unlink(socket_path)
    except OSError:
        pass
    listener.bind(socket_path)
    os.chmod(socket_path, 0o600)
    listener.listen(4)

    ready_r, ready_w = os.pipe()
    if os.fork() != 0:  # the caller's side: wait for the terminal to exist, then get out of the way
        os.close(ready_w)
        ok = os.read(ready_r, 2)
        os.close(ready_r)
        listener.close()
        return 0 if ok == b"ok" else 1
    os.close(ready_r)

    # Detached: our own session, no controlling terminal, none of the caller's standard streams.
    os.setsid()
    devnull = os.open(os.devnull, os.O_RDWR)
    os.dup2(devnull, 0)
    os.dup2(devnull, 1)
    log = os.environ.get("POINTBRIDGE_TERMINAL_LOG")
    if log:
        try:
            errfd = os.open(log, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
            os.dup2(errfd, 2)
            if errfd > 2:
                os.close(errfd)
        except OSError:
            os.dup2(devnull, 2)
    else:
        os.dup2(devnull, 2)
    if devnull > 2:
        os.close(devnull)

    # Sized before the program starts, so it never sees a 0x0 terminal and a later resize can't race it.
    master, slave = os.openpty()
    set_size(master, cols, rows)
    pid = os.fork()
    if pid == 0:
        os.close(master)
        listener.close()
        if hasattr(os, "login_tty"):
            os.login_tty(slave)
        else:  # Python before 3.11
            os.setsid()
            fcntl.ioctl(slave, termios.TIOCSCTTY, 0)
            for fd in (0, 1, 2):
                os.dup2(slave, fd)
            if slave > 2:
                os.close(slave)
        try:
            os.chdir(cwd)
        except OSError:
            pass
        signal.signal(signal.SIGPIPE, signal.SIG_DFL)
        signal.signal(signal.SIGHUP, signal.SIG_DFL)
        try:
            os.execvp(program[0], program)
        except OSError as e:
            os.write(2, ("pointbridge: couldn't start %s: %s\r\n" % (program[0], e.strerror)).encode())
        os._exit(127)
    os.close(slave)

    created = int(time.time() * 1000)
    if registry:
        entry = {"id": os.path.basename(socket_path)[:-5] if socket_path.endswith(".sock") else os.path.basename(socket_path),
                 "pid": os.getpid(), "shell": pid, "socket": socket_path, "cwd": cwd,
                 "name": os.path.basename(program[0]), "program": program,
                 "cols": cols, "rows": rows, "created": created}
        try:
            parent = os.path.dirname(registry)
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(registry, "w") as f:
                json.dump(entry, f)
        except OSError:
            registry = None
    os.write(ready_w, b"ok")
    os.close(ready_w)

    return serve(listener, socket_path, registry, master, pid, cwd, program, cols, rows, created)


def serve(listener, socket_path, registry, master, pid, cwd, program, cols, rows, created):
    asked = {"hangup": False}

    def on_term(signum, frame_):
        asked["hangup"] = True

    signal.signal(signal.SIGTERM, on_term)
    signal.signal(signal.SIGINT, signal.SIG_IGN)
    signal.signal(signal.SIGHUP, signal.SIG_IGN)  # losing a terminal of our own must not end the program

    os.set_blocking(master, False)
    client = None
    inbuf = b""
    outbuf = b""          # frames waiting for the client
    pending = b""         # bytes waiting to be typed into the terminal
    replay = bytearray()
    hung_up_at = None
    killed = False
    status = None
    master_open = True
    exit_line = None
    exited_at = None
    posting = False      # the status is in the client's queue
    delivered = False    # ...and has gone out, so nobody is waiting for it any more

    def close_client():
        nonlocal client, inbuf, outbuf
        if client is not None:
            try:
                client.close()
            except OSError:
                pass
        client, inbuf, outbuf = None, b"", b""

    def send(data):
        nonlocal outbuf
        if client is not None:
            outbuf += data

    def signal_group(number):
        try:
            os.killpg(pid, number)
        except OSError:
            try:
                os.kill(pid, number)
            except OSError:
                pass

    def hang_up():
        nonlocal hung_up_at
        if hung_up_at is not None:
            return
        hung_up_at = time.monotonic()
        signal_group(signal.SIGHUP)

    while True:
        if asked["hangup"]:
            hang_up()
        if status is None:
            try:
                done, raw = os.waitpid(pid, os.WNOHANG)
                if done == pid:
                    status = raw
            except ChildProcessError:
                status = 0
        if status is None and hung_up_at is not None and not killed and time.monotonic() - hung_up_at > HANGUP_GRACE:
            killed = True
            signal_group(signal.SIGKILL)
        if status is not None and not master_open and exit_line is None:
            exit_line = ("signal:%d" % os.WTERMSIG(status)) if os.WIFSIGNALED(status) else \
                ("exit:%d" % (os.WEXITSTATUS(status) if os.WIFEXITED(status) else 1))
            exited_at = time.monotonic()
            if client is not None:
                send(frame(b"x", exit_line.encode()))
                posting = True
        if posting and not outbuf and client is not None:
            delivered = True
        # The program is gone: leave once its status has reached a client, or once nobody has come for it.
        if exit_line is not None and (delivered or time.monotonic() - exited_at > EXIT_LINGER):
            break

        readers = [listener]
        if master_open:
            readers.append(master)
        if client is not None:
            readers.append(client)
        writers = []
        if pending and master_open:
            writers.append(master)
        if outbuf and client is not None:
            writers.append(client)
        if status is not None:
            timeout = 0.05
        elif client is not None or hung_up_at is not None:
            timeout = 0.25
        else:
            timeout = 1.0
        try:
            r, w, _ = select.select(readers, writers, [], timeout)
        except InterruptedError:
            continue

        if status is not None and master_open and master not in r:
            master_open = False  # the program has gone and its output is drained
            continue

        if listener in r:
            try:
                fresh, _ = listener.accept()
                fresh.setblocking(False)
                close_client()
                client = fresh
                hello = {"pid": os.getpid(), "shell": pid, "cwd": cwd, "name": os.path.basename(program[0]),
                         "program": program, "cols": cols, "rows": rows, "created": created, "replay": len(replay)}
                outbuf = frame(b"i", json.dumps(hello).encode())
                if replay:
                    outbuf += frame(b"o", bytes(replay))
                if exit_line is not None:
                    outbuf += frame(b"x", exit_line.encode())
                    posting = True
            except OSError:
                pass

        if master_open and master in r:
            try:
                data = os.read(master, 65536)
            except BlockingIOError:
                data = None
            except OSError as e:
                if e.errno != errno.EIO:
                    raise
                data = b""
            if data == b"":
                master_open = False
            elif data:
                replay.extend(data)
                if len(replay) > REPLAY_BYTES:
                    del replay[:len(replay) - REPLAY_BYTES]
                send(frame(b"o", data))

        if pending and master in w:
            try:
                n = os.write(master, pending)
                pending = pending[n:]
            except (BlockingIOError, InterruptedError):
                pass
            except OSError:
                pending = b""

        if client is not None and client in w and outbuf:
            try:
                n = client.send(outbuf)
                outbuf = outbuf[n:]
            except (BlockingIOError, InterruptedError):
                pass
            except OSError:
                close_client()

        if client is not None and client in r:
            try:
                chunk = client.recv(65536)
            except (BlockingIOError, InterruptedError):
                chunk = None
            except OSError:
                chunk = b""
            if chunk == b"":
                close_client()  # Pointbridge went away; the program keeps running
            elif chunk:
                inbuf += chunk
                while len(inbuf) >= 5:
                    kind = inbuf[0:1]
                    size = struct.unpack(">I", inbuf[1:5])[0]
                    if len(inbuf) < 5 + size:
                        break
                    payload = inbuf[5:5 + size]
                    inbuf = inbuf[5 + size:]
                    if kind == b"d":
                        pending += payload
                    elif kind == b"r" and size >= 4:
                        cols, rows = struct.unpack(">HH", payload[:4])
                        try:
                            set_size(master, cols, rows)
                        except OSError:
                            pass
                    elif kind == b"k" and size >= 1:
                        try:
                            os.killpg(os.tcgetpgrp(master), payload[0])
                        except OSError:
                            signal_group(payload[0])
                    elif kind == b"q":
                        hang_up()

    close_client()
    try:
        listener.close()
    except OSError:
        pass
    for path in (socket_path, registry):
        if path:
            try:
                os.unlink(path)
            except OSError:
                pass
    try:
        os.close(master)
    except OSError:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
