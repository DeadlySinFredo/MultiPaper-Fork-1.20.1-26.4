#!/usr/bin/env python3
"""Minimal RCON client: rcon.py host port password command..."""
import socket, struct, sys

def pkt(i, t, body):
    b = body.encode() + b"\x00\x00"
    return struct.pack("<iii", len(b) + 8, i, t) + b

def recv(s):
    n = struct.unpack("<i", s.recv(4))[0]
    d = b""
    while len(d) < n:
        d += s.recv(n - len(d))
    i, t = struct.unpack("<ii", d[:8])
    return i, d[8:-2].decode(errors="replace")

host, port, pw = sys.argv[1], int(sys.argv[2]), sys.argv[3]
s = socket.create_connection((host, port), timeout=15)
s.sendall(pkt(1, 3, pw))
if recv(s)[0] == -1:
    sys.exit("auth failed")
for cmd in sys.argv[4:]:
    s.sendall(pkt(2, 2, cmd))
    print(recv(s)[1])
