#!/usr/bin/env python3
"""A tiny stand-in 1.8.9 server (protocol 47, offline, no compression) for testing Prism on a
real client: it logs the player in, sends a small stone floor, keeps the connection alive, echoes
chat and prints every chat message it gets. It is not a Minecraft server.

    python3 server.py <port> <control dir>

Writing a line to <control dir>/say makes the server send it as a system chat message.
"""
import json
import os
import socket
import struct
import sys
import threading
import time
import uuid


def varint(n):
    out = b""
    n &= 0xFFFFFFFF
    while True:
        b = n & 0x7F
        n >>= 7
        out += bytes([b | (0x80 if n else 0)])
        if not n:
            return out


def string(s):
    b = s.encode()
    return varint(len(b)) + b


def read_varint(f):
    n, shift = 0, 0
    while True:
        c = f.read(1)
        if not c:
            raise EOFError
        b = c[0]
        n |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            return n


def read_string(buf, i):
    n, shift = 0, 0
    while True:
        b = buf[i]
        i += 1
        n |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            break
    return buf[i:i + n].decode(), i + n


class Client:
    def __init__(self, sock, control):
        self.sock = sock
        self.f = sock.makefile("rb")
        self.control = control
        self.lock = threading.Lock()
        self.open = True

    def send(self, pid, data=b""):
        body = varint(pid) + data
        with self.lock:
            self.sock.sendall(varint(len(body)) + body)

    def read(self):
        length = read_varint(self.f)
        body = self.f.read(length)
        i, pid, shift = 0, 0, 0
        while True:
            b = body[i]
            i += 1
            pid |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                break
        return pid, body[i:]

    def chat(self, text, pos=1):
        self.send(0x02, string(json.dumps({"text": text})) + bytes([pos]))

    def run(self):
        pid, data = self.read()   # handshake
        _, i = read_varint_from(data, 0)
        _, i = read_string(data, i)
        i += 2
        state, _ = read_varint_from(data, i)
        if state == 1:   # server list ping
            self.status()
            return
        pid, data = self.read()   # login start
        name, _ = read_string(data, 0)
        self.send(0x02, string(str(uuid.uuid3(uuid.NAMESPACE_OID, "OfflinePlayer:" + name))) + string(name))
        print(f"login {name}", flush=True)
        # join game: entity 1, survival, overworld, easy, 20 players, flat, no reduced debug
        self.send(0x01, struct.pack(">iBbBB", 1, 0, 0, 1, 20) + string("flat") + b"\x00")
        self.send(0x05, struct.pack(">q", position(0, 4, 0)))
        self.send(0x39, struct.pack(">bff", 0, 0.05, 0.1))
        for cx in range(-1, 2):
            for cz in range(-1, 2):
                self.send(0x21, chunk(cx, cz))
        self.send(0x08, struct.pack(">dddffb", 0.5, 4.0, 0.5, 0.0, 0.0, 0))
        print("in game", flush=True)
        threading.Thread(target=self.keepalive, daemon=True).start()
        threading.Thread(target=self.watch, daemon=True).start()
        while True:
            pid, data = self.read()
            if pid == 0x01:
                msg, _ = read_string(data, 0)
                print(f"SERVER GOT CHAT {msg}", flush=True)
                if not msg.startswith("/"):
                    self.chat(f"<{name}> {msg}", 0)

    def status(self):
        self.read()   # request
        self.send(0x00, string(json.dumps({"version": {"name": "1.8.9", "protocol": 47},
                                           "players": {"max": 20, "online": 0}, "description": {"text": "Prism test"}})))
        pid, data = self.read()
        self.send(0x01, data)

    def keepalive(self):
        n = 0
        while self.open:
            time.sleep(5)
            n += 1
            try:
                self.send(0x00, varint(n))
            except OSError:
                return

    def watch(self):
        path = os.path.join(self.control, "say")
        while self.open:
            if os.path.exists(path):
                for line in open(path).read().splitlines():
                    self.chat(line)
                os.remove(path)
            time.sleep(0.1)


def read_varint_from(buf, i):
    n, shift = 0, 0
    while True:
        b = buf[i]
        i += 1
        n |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            return n, i


def position(x, y, z):
    return ((x & 0x3FFFFFF) << 38) | ((y & 0xFFF) << 26) | (z & 0x3FFFFFF)


def chunk(cx, cz):
    """One section (y 0-15): stone at y 0-2, grass at y 3, full light, plains."""
    blocks = bytearray()
    for y in range(16):
        for z in range(16):
            for x in range(16):
                block = 1 if y < 3 else 2 if y == 3 else 0
                blocks += struct.pack("<H", block << 4)
    light = bytes([0xFF]) * 2048
    data = bytes(blocks) + light + light + bytes([1]) * 256
    return struct.pack(">ii?H", cx, cz, True, 1) + varint(len(data)) + data


def main(port, control):
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen()
    print(f"listening on {port}", flush=True)
    while True:
        sock, _ = srv.accept()
        c = Client(sock, control)

        def run(c=c):
            try:
                c.run()
            except (EOFError, OSError, IndexError):
                pass
            finally:
                c.open = False
                print("disconnected", flush=True)
        threading.Thread(target=run, daemon=True).start()


if __name__ == "__main__":
    main(int(sys.argv[1]), sys.argv[2])
