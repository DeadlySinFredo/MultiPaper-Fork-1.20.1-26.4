"""usage: python3 -I ground-test.py <ip s1> <ip s2> [port] [password] [rounds]
Both servers load new ground next to each other at the same moment, each round somewhere else. Neither may keep the
other waiting: fails when one command takes 10 s or more (the time limit of a chunk request is 15 s). Works without
players. Prints GROUND TEST PASSED/FAILED."""
import socket, struct, sys, threading, time

class Rcon:
    def __init__(self, host, port, password):
        self.s = socket.create_connection((host, port), 10); self.s.settimeout(120); self.send(3, password)
    def send(self, kind, text):
        body = struct.pack('<ii', 1, kind) + text.encode() + b'\0\0'
        self.s.sendall(struct.pack('<i', len(body)) + body)
        size = struct.unpack('<i', self.read(4))[0]; return self.read(size)[8:-2].decode(errors='replace')
    def read(self, n):
        b = b''
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c: raise EOFError('rcon closed')
            b += c
        return b
    def __call__(self, command): return self.send(2, command)

ips = sys.argv[1:3]; port = int(sys.argv[3]) if len(sys.argv) > 3 else 25575
password = sys.argv[4] if len(sys.argv) > 4 else 'mpctest'; rounds = int(sys.argv[5]) if len(sys.argv) > 5 else 40
servers = [Rcon(ip, port, password) for ip in ips]; slow = 0; worst = 0
for n in range(rounds):
    took = [0, 0]; gap = (0, 1, 2, 4, 8, 10, 12, 16)[n % 8]; x = 2000 + n * 1000
    def load(i):
        cx = x // 16 + (4 + gap if i else 0); start = time.time()
        for z in (0, 3):  # one chunk after the other: the second one is wanted while the first one's neighbours still load
            servers[i](f'forceload add {cx * 16} {z * 16} {(cx + 3) * 16} {(z + 2) * 16}')
            servers[i](f'setblock {cx * 16 + 8} 300 {z * 16 + 8} minecraft:stone')
        took[i] = time.time() - start
    threads = [threading.Thread(target=load, args=(i,)) for i in (0, 1)]
    for t in threads: t.start()
    for t in threads: t.join()
    bad = max(took) >= 10; slow += bad; worst = max(worst, *took)
    if bad: print(f'  FAIL round {n}, {gap} chunks apart at x={x}: s1 {took[0]:.1f} s, s2 {took[1]:.1f} s  {time.strftime("%H:%M:%S")}', flush=True)
    for s in servers: s('forceload remove all')
print(f'  {rounds} rounds, slowest {worst:.1f} s')
print('GROUND TEST PASSED' if not slow else f'GROUND TEST FAILED ({slow} of {rounds} rounds stalled)')
sys.exit(1 if slow else 0)
