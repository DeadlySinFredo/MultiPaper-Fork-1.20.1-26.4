"""usage: python3 -I kill-test.py <ip s1> <ip s2> [port] [password] [rounds]
Summons a cow on one server and kills it on the other one as soon as it is there. It must be gone on both servers.
Works without players. Prints KILL TEST PASSED/FAILED."""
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
password = sys.argv[4] if len(sys.argv) > 4 else 'mpctest'; rounds = int(sys.argv[5]) if len(sys.argv) > 5 else 100
servers = [Rcon(ip, port, password) for ip in ips]
for s in servers: s('forceload add 0 0 31 15')
time.sleep(3); random.seed(1); failed = 0
servers[0]('fill 0 99 0 31 99 15 minecraft:stone'); servers[0]('fill 0 100 0 31 104 15 minecraft:air'); time.sleep(1)
for a, b in ((0, 1), (1, 0)):
    never = 0
    for i in range(rounds):
        x = 4 + 16 * (i % 2); tag = f'k{a}n{i}'
        servers[a](f'summon minecraft:cow {x} 100 8 {{Tags:["{tag}","mpkill"],NoAI:1b}}'); end = time.time() + 5
        while 'passed' not in servers[b](f'execute if entity @e[tag={tag}]'):
            if time.time() > end: never += 1; break
        if i % 4 == 3: time.sleep(random.random() * 0.1)
        servers[b](f'kill @e[tag={tag}]')
    time.sleep(6)
    left = [i for i in range(rounds) if any('passed' in s(f'execute if entity @e[tag=k{a}n{i}]') for s in servers)]
    failed += len(left) + never
    print(f"  {'ok  ' if not left and not never else 'FAIL'} summoned on s{a + 1}, killed on s{b + 1}: {len(left)} of {rounds} still alive, {never} never arrived", flush=True)
    for i in left[:5]:
        for n, s in enumerate(servers): print(f'         k{a}n{i} on s{n + 1}:', *(s(f'data get entity @e[tag=k{a}n{i},limit=1] {k}')[-60:] for k in ('Health', 'DeathTime', 'Pos')), flush=True)
    for s in servers: s('kill @e[tag=mpkill]')
    time.sleep(3)
print('KILL TEST PASSED' if not failed else f'KILL TEST FAILED ({failed})')
sys.exit(1 if failed else 0)
