"""usage: python3 -I race-test.py <ip s1> <ip s2> [port] [password] [rounds]
Changes the same block twice within 0 to 150 ms (the echo needs a tick or two to come back), on each server in turn, and checks that both servers end up with the
last change. One of the two servers does not own the chunk: the owner's echo of the first change must not undo the
second one. Works without players. Prints RACE TEST PASSED/FAILED."""
import random, socket, struct, sys, time

class Rcon:
    def __init__(self, host, port, password):
        self.s = socket.create_connection((host, port), 10); self.s.settimeout(30); self.send(3, password)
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
servers = [Rcon(ip, port, password) for ip in ips]; names = ['s1', 's2']
for s in servers: s('forceload add 0 0 31 15')
time.sleep(3)
spots = [(1 + 3 * (i % 10), 110 + 3 * (i // 10)) for i in range(rounds)]
failed = 0; random.seed(1)
def pause(): time.sleep(random.random() * 0.15)
when = ''
def clear():
    for y in range(109, 109 + 3 * (rounds // 10 + 1), 3): servers[0](f'fill 0 {y} 0 31 {y + 2} 15 minecraft:air')
    time.sleep(1.5)
def check(name, a, z, wanted):
    """wanted: (x, y) -> list of commands that must pass (execute if ...) on both servers"""
    global failed
    time.sleep(2.5)
    for i, s in enumerate(servers):
        missing = {n: m for n, (x, y) in enumerate(spots) if (m := [k for k, c in enumerate(wanted(x, y)) if 'passed' not in s(c)])}
        lost = len(missing); failed += lost
        print(f"  {'ok  ' if not lost else 'FAIL'} {name}, done on {names[a]}, seen on {names[i]}: {lost} of {rounds} lost", flush=True)
        if lost: print(f'         round: missing parts {missing}, changed {when}', flush=True)
clear()
for a, z in ((0, 3), (1, 10)):
    s = servers[a]
    for x, y in spots:
        s(f'setblock {x} {y} {z} minecraft:redstone_lamp'); pause(); s(f'setblock {x + 1} {y} {z} minecraft:redstone_block')
    check('lamp placed, then powered', a, z, lambda x, y: [f'execute if block {x} {y} {z} minecraft:redstone_lamp[lit=true]'])
    clear()
    for x, y in spots:
        s(f'setblock {x} {y} {z} minecraft:barrel'); pause(); s(f'item replace block {x} {y} {z} container.0 with minecraft:diamond 5')
    check('barrel placed, then filled', a, z, lambda x, y: [f'execute if data block {x} {y} {z} Items[{{Slot:0b}}]'])
    when = time.strftime('%H:%M:%S')
    for x, y in spots:
        for slot in (1, 2, 3): s(f'item replace block {x} {y} {z} container.{slot} with minecraft:emerald {slot}'); pause()
    when += time.strftime(' to %H:%M:%S')
    check('three slots filled in a row', a, z, lambda x, y: [f'execute if data block {x} {y} {z} Items[{{Slot:{k}b}}]' for k in (0, 1, 2, 3)])
    clear()
print('RACE TEST PASSED' if not failed else f'RACE TEST FAILED ({failed} lost)')
sys.exit(1 if failed else 0)
