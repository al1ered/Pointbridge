#!/usr/bin/env python3
"""Pointbridge terminal helper (REMOTE.md, Terminal): runs a program in a pseudo-terminal for Pointbridge.

    pty_host.py COLS ROWS CWD -- PROGRAM [ARGS...]

The program starts in a new session whose controlling terminal is the pty, sized COLS x ROWS, in CWD.
Everything it writes to the terminal is copied to stdout as raw bytes. Stdin carries framed messages,
each one type byte, a big-endian 32-bit payload length and the payload:

    d BYTES          type BYTES into the terminal
    r COLS ROWS      resize (two big-endian 16-bit numbers); the program gets SIGWINCH
    k SIGNAL         send a signal (one byte) to the terminal's foreground process group

Closing stdin (or SIGTERM) hangs up: SIGHUP to the program's process group, SIGKILL two seconds later if it
is still running. When the program has exited and its output is drained, the last line on stderr is
"exit:N" (its exit status) or "signal:N" (killed by that signal), and the helper exits with 0.
"""

import errno
import fcntl
import os
import select
import signal
import struct
import sys
import termios
import time

HANGUP_GRACE = 2.0


def set_size(fd, cols, rows):
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", max(1, rows), max(1, cols), 0, 0))


def main():
    try:
        split = sys.argv.index("--")
        cols, rows, cwd = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
        argv = sys.argv[split + 1:]
        if not argv:
            raise ValueError("no program")
    except (ValueError, IndexError):
        sys.stderr.write("usage: pty_host.py COLS ROWS CWD -- PROGRAM [ARGS...]\n")
        return 2

    # Sized before the program starts, so it never sees a 0x0 terminal and a later resize can't race it.
    master, slave = os.openpty()
    set_size(master, cols, rows)
    pid = os.fork()
    if pid == 0:
        os.close(master)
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
        try:
            os.execvp(argv[0], argv)
        except OSError as e:
            os.write(2, ("pointbridge: couldn't start %s: %s\r\n" % (argv[0], e.strerror)).encode())
        os._exit(127)
    os.close(slave)

    hangup = {"asked": False}

    def on_term(signum, frame):
        hangup["asked"] = True

    signal.signal(signal.SIGTERM, on_term)
    signal.signal(signal.SIGINT, signal.SIG_IGN)
    signal.signal(signal.SIGHUP, on_term)

    os.set_blocking(master, False)
    stdin = sys.stdin.fileno()
    stdout = sys.stdout.fileno()
    inbuf = b""
    pending = b""          # bytes waiting to be typed into the terminal
    stdin_open = True
    hung_up_at = None
    status = None
    master_open = True

    def hang_up():
        nonlocal hung_up_at
        if hung_up_at is not None:
            return
        hung_up_at = time.monotonic()
        for target in (lambda: os.killpg(pid, signal.SIGHUP), lambda: os.kill(pid, signal.SIGHUP)):
            try:
                target()
                break
            except OSError:
                continue

    def write_out(data):
        view = memoryview(data)
        while view:
            try:
                n = os.write(stdout, view)
                view = view[n:]
            except InterruptedError:
                continue
            except BlockingIOError:
                select.select([], [stdout], [], 1)
            except BrokenPipeError:
                hang_up()
                return False
        return True

    while True:
        if hangup["asked"]:
            hang_up()
        if status is None:
            try:
                done, raw = os.waitpid(pid, os.WNOHANG)
                if done == pid:
                    status = raw
            except ChildProcessError:
                status = 0
        if hung_up_at is not None and status is None and time.monotonic() - hung_up_at > HANGUP_GRACE:
            for target in (lambda: os.killpg(pid, signal.SIGKILL), lambda: os.kill(pid, signal.SIGKILL)):
                try:
                    target()
                except OSError:
                    pass
        if status is not None and not master_open:
            break

        readers = []
        if master_open:
            readers.append(master)
        if stdin_open:
            readers.append(stdin)
        writers = [master] if pending and master_open else []
        # Once the program is gone, only drain what it left in the terminal.
        timeout = 0.05 if status is not None else 0.25
        try:
            r, w, _ = select.select(readers, writers, [], timeout)
        except InterruptedError:
            continue

        if status is not None and master in readers and master not in r:
            master_open = False  # nothing more buffered
            continue

        if master in r:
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
                if status is None:
                    try:
                        _, status = os.waitpid(pid, 0) if hung_up_at is None else wait_with_kill(pid, hung_up_at)
                    except ChildProcessError:
                        status = 0
            elif data:
                if not write_out(data):
                    stdin_open = False

        if master in w and pending:
            try:
                n = os.write(master, pending)
                pending = pending[n:]
            except (BlockingIOError, InterruptedError):
                pass
            except OSError:
                pending = b""

        if stdin in r:
            try:
                chunk = os.read(stdin, 65536)
            except InterruptedError:
                chunk = None
            if chunk == b"":
                stdin_open = False
                hang_up()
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
                        c, rw = struct.unpack(">HH", payload[:4])
                        try:
                            set_size(master, c, rw)
                        except OSError:
                            pass
                    elif kind == b"k" and size >= 1:
                        try:
                            os.killpg(os.tcgetpgrp(master), payload[0])
                        except OSError:
                            try:
                                os.killpg(pid, payload[0])
                            except OSError:
                                pass

    try:
        os.close(master)
    except OSError:
        pass
    if os.WIFSIGNALED(status):
        sys.stderr.write("signal:%d\n" % os.WTERMSIG(status))
    else:
        sys.stderr.write("exit:%d\n" % (os.WEXITSTATUS(status) if os.WIFEXITED(status) else 1))
    sys.stderr.flush()
    return 0


def wait_with_kill(pid, since):
    while True:
        done, raw = os.waitpid(pid, os.WNOHANG)
        if done == pid:
            return done, raw
        if time.monotonic() - since > HANGUP_GRACE:
            for target in (lambda: os.killpg(pid, signal.SIGKILL), lambda: os.kill(pid, signal.SIGKILL)):
                try:
                    target()
                except OSError:
                    pass
        time.sleep(0.02)


if __name__ == "__main__":
    sys.exit(main())
