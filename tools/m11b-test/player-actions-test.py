"""usage: python3 -I player-actions-test.py <ip s1> <ip s2> <client jdk> <client install dir> <out dir> [checks]
What two players do by hand on two servers of one world: alice on s1, bob on s2 (through Velocity). Items are counted
after every step: none may get lost or appear twice. checks: comma separated, default all. Needs a running cluster
and Velocity as gameplay-test.sh sets them up. Prints PLAYER ACTIONS TEST PASSED/FAILED."""
import json, os, re, socket, struct, subprocess, sys, threading, time

class Rcon:
    def __init__(self, host):
        self.s = socket.create_connection((host, 25575), 10); self.s.settimeout(30); self.send(3, 'mpctest')
    def send(self, kind, text):
        body = struct.pack('<ii', 1, kind) + text.encode() + b'\0\0'
        self.s.sendall(struct.pack('<i', len(body)) + body)
        return self.read(struct.unpack('<i', self.read(4))[0])[8:-2].decode(errors='replace')
    def read(self, n):
        b = b''
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c: raise EOFError('rcon closed')
            b += c
        return b
    def __call__(self, command): return re.sub('§.', '', self.send(2, command))

ip1, ip2, jdk, client, out = sys.argv[1:6]
only = sys.argv[6].split(',') if len(sys.argv) > 6 else None
s1, s2 = Rcon(ip1), Rcon(ip2)
os.makedirs(out, exist_ok=True)
conf = os.path.realpath(jdk + '/conf')
failed = []

class Player:
    def __init__(self, name, host, server):
        self.name, self.host, self.server = name, host, server; self.join()
    def join(self):
        self.lines = []
        self.p = subprocess.Popen(['docker', 'run', '-i', '--rm', '--name', 'mpc-test-' + self.name, '--network', 'mpc-test-net', '--user', f'{os.getuid()}:{os.getgid()}',
            '-v', f'{jdk}:/jdk:ro', '-v', f'{conf}:{conf}:ro', '-v', f'{client}:/client:ro', 'debian:12', '/jdk/bin/java', '-cp', '/client/lib/*',
            'multipapercloud.testclient.Main', self.host, '25565', self.name], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        threading.Thread(target=self.reader, args=(self.p, self.lines), daemon=True).start()
        if not self.wait('LOGIN 1', 40): raise SystemExit(f'{self.name} does not join: {self.lines[-3:]}')
    def reader(self, p, lines):
        with open(f'{out}/{self.name}.log', 'a') as log:
            for line in p.stdout: lines.append(line.rstrip()); log.write(f'{time.time():.2f} {line}'); log.flush()
    def wait(self, start, seconds, since=0):
        end = time.time() + seconds
        while time.time() < end:
            if any(l.startswith(start) for l in self.lines[since:]): return True
            time.sleep(0.05)
        return False
    def do(self, line): self.p.stdin.write(line + '\n'); self.p.stdin.flush()
    def quit(self): self.p.stdin.close(); self.p.wait(20); time.sleep(3)
    def open(self, x, y, z):
        n = len(self.lines); self.do(f'!use {x} {y} {z}'); return self.wait('OPEN', 5, n) and self.wait('CONTENT', 5, n)

def check(name, ok, detail=''):
    print(f"  {'ok  ' if ok else 'FAIL'} {name}" + ('' if ok else f'  [{detail}]'), flush=True)
    if not ok: failed.append(name)
    return ok
def until(f, seconds=8):
    end = time.time() + seconds
    while True:
        r = f()
        if r or time.time() > end: return r
        time.sleep(0.3)
def both(command): s1(command); s2(command)

def held(player, item='diamond'):
    m = re.search(r'(\d+) (?:matching )?item', player.server(f'clear {player.name} minecraft:{item} 0')); return int(m[1]) if m else 0
def chest(server, x, y, z, item='diamond', slots=27):
    total = 0
    for slot in range(slots):
        r = server(f'data get block {x} {y} {z} Items[{{Slot:{slot}b,id:"minecraft:{item}"}}]')
        m = re.search(r'[Cc]ount: (\d+)', r); total += int(m[1]) if m else 0
    return total
def ground(server, item='diamond'):
    # every item entity is asked on its own: `data get` only takes one
    total = 0
    server('tag @e[type=minecraft:item] remove mpcount')
    for _ in range(80):
        r = server('data get entity @e[type=minecraft:item,tag=!mpcount,limit=1,sort=arbitrary] Item')
        if 'following' not in r: break
        if f'minecraft:{item}' in r: m = re.search(r'[Cc]ount: (\d+)', r); total += int(m[1]) if m else 1
        server('tag @e[type=minecraft:item,tag=!mpcount,limit=1,sort=arbitrary] add mpcount')
    server('tag @e[type=minecraft:item] remove mpcount')
    return total

alice, bob = Player('alice', 'mpc-test-velocity', s1), Player('bob', 's2.mpc-test', s2)
time.sleep(3)
for s in (s1, s2):
    s('forceload add 0 0 31 31')
    for rule, value in (('doMobSpawning', 'false'), ('spawn_mobs', 'false'), ('keepInventory', 'false'), ('keep_inventory', 'false'), ('doImmediateRespawn', 'false')): s(f'gamerule {rule} {value}')
s1('fill 0 99 0 31 99 31 minecraft:stone'); s1('fill 0 100 0 31 106 31 minecraft:air')
s1('gamemode survival alice'); s2('gamemode survival bob')
s1('tp alice 8.5 100 8.5'); s2('tp bob 10.5 100 8.5'); time.sleep(3)
# the clients do not fall: keep them fed and unhurt between the checks
for p in (alice, bob): p.server(f'effect give {p.name} minecraft:saturation 9999 1 true')

def clean():
    s1('clear alice'); s2('clear bob'); both('kill @e[type=minecraft:item]'); time.sleep(0.5)
def sees(p, kind, since=0): return any(l.startswith(kind) for l in p.lines[since:])

def chests():
    """each player takes and puts items in a chest, one of the two does not own its chunk"""
    print('chests by hand:')
    s1('setblock 9 100 10 minecraft:chest'); s1('setblock 9 101 10 minecraft:air'); time.sleep(1)
    for i, slot in enumerate((0, 1, 2, 3)): s1(f'item replace block 9 100 10 container.{slot} with minecraft:diamond {10 + i}')
    time.sleep(1); total = 46
    for p, other in ((alice, s2), (bob, s1)):
        if not check(f'{p.name} opens the chest', p.open(9, 100, 10), p.lines[-3:]): continue
        before = held(p); p.do('!click 0 shift' if p is alice else '!click 1 shift'); time.sleep(1.5)
        check(f'{p.name} takes a stack with a shift click', held(p) > before, f'{before} -> {held(p)}')
        got = [chest(s1, 9, 100, 10), chest(s2, 9, 100, 10)]
        check(f'the chest has the rest on both servers', got[0] == got[1] == total - held(alice) - held(bob), f'chest {got}, alice {held(alice)}, bob {held(bob)}, all {total}')
        # hotbar slots follow the 27 of the chest and the 27 of the inventory; a shift click fills them from the right
        n = len(p.lines); p.do('!close'); time.sleep(0.5)
    for p in (alice, bob):
        p.open(9, 100, 10); 
        for slot in range(54, 63): p.do(f'!click {slot} shift')
        time.sleep(1.5); check(f'{p.name} puts the diamonds back', held(p) == 0, held(p)); p.do('!close'); time.sleep(0.5)
    got = [chest(s1, 9, 100, 10), chest(s2, 9, 100, 10)]; check('all 46 diamonds are in the chest on both servers', got == [total, total], got)

def rush():
    """both click the same slots at the same time: items must neither vanish nor double"""
    print('both players grab the same stacks at once:')
    bad = []
    for round_ in range(12):
        clean(); s1('setblock 9 100 10 minecraft:air'); time.sleep(0.4); s1('setblock 9 100 10 minecraft:chest'); time.sleep(0.4)
        for slot in range(6): s1(f'item replace block 9 100 10 container.{slot} with minecraft:diamond 8')
        time.sleep(0.6)
        if not (alice.open(9, 100, 10) and bob.open(9, 100, 10)): bad.append(f'round {round_}: chest does not open'); continue
        for slot in range(6): alice.do(f'!click {slot} shift'); bob.do(f'!click {slot} shift')
        time.sleep(0.2); alice.do('!close'); bob.do('!close'); time.sleep(1.5)
        a, b, c, d = held(alice), held(bob), chest(s1, 9, 100, 10, slots=9), chest(s2, 9, 100, 10, slots=9)
        if a + b + c != 48 or c != d: bad.append(f'round {round_}: alice {a} + bob {b} + chest {c}/{d} instead of 48')
    check('48 diamonds stay 48 in 12 rounds', not bad, '; '.join(bad[:4]) + (f' ... {len(bad)} rounds' if len(bad) > 4 else ''))

def cursor():
    """leaving the server with a stack on the cursor and the chest open"""
    print('leaving with an open chest and a stack on the cursor:')
    for p, again in ((alice, 'mpc-test-velocity'), (bob, 's2.mpc-test')):
        clean(); s1('setblock 9 100 10 minecraft:air'); time.sleep(0.4); s1('setblock 9 100 10 minecraft:chest'); time.sleep(0.5)
        s1('item replace block 9 100 10 container.0 with minecraft:diamond 20'); time.sleep(1)
        p.open(9, 100, 10); p.do('!click 0'); time.sleep(1); p.quit(); time.sleep(2)
        p.join(); time.sleep(4)
        a, c, d, g = held(p), chest(s1, 9, 100, 10), chest(s2, 9, 100, 10), ground(s1)
        check(f'20 diamonds stay 20 after {p.name} left', a + c + g == 20 and c == d, f'{p.name} {a}, chest {c}/{d}, ground {g}')

def hop():
    """leave s1, join s2, give everything away, leave again at once with a change under way, join again"""
    print('quick server hopping:')
    clean(); s1('setblock 9 100 10 minecraft:air'); time.sleep(0.4); s1('setblock 9 100 10 minecraft:chest'); s1('setblock 9 100 12 minecraft:crafting_table'); time.sleep(0.5)
    s1('tp alice 8.5 100 8.5'); s1('item replace entity alice hotbar.0 with minecraft:diamond 20'); s1('item replace entity alice hotbar.1 with minecraft:dirt 1'); time.sleep(1)
    alice.quit(); alice.host, alice.server = 's2.mpc-test', s2
    try:
        alice.join(); time.sleep(1.5); alice.open(9, 100, 10); alice.do('!click 54 shift'); time.sleep(0.5); alice.do('!close'); time.sleep(0.2)
        alice.open(9, 100, 12); alice.do('!click 38'); alice.do('!click 1'); time.sleep(0.1)
    finally:
        alice.p.stdin.close(); alice.p.wait(20); time.sleep(4); alice.host, alice.server = 'mpc-test-velocity', s1; alice.join(); time.sleep(3)
    a, c, g = held(alice), chest(s1, 9, 100, 10), ground(s1); check('20 diamonds stay 20', a + c + g == 20, f'alice {a}, chest {c}, ground {g}'); s1('setblock 9 100 12 minecraft:air')

def drops():
    print('dropping and picking up:')
    for p, q in ((alice, bob), (bob, alice)):
        clean(); p.server(f'tp {p.name} 8.5 100 14.5'); q.server(f'tp {q.name} 20.5 100 20.5'); time.sleep(1.5)
        p.server(f'item replace entity {p.name} weapon.mainhand with minecraft:diamond 13'); time.sleep(0.5); p.do('!drop'); time.sleep(1)
        p.server(f'tp {p.name} 3.5 100 26.5'); time.sleep(1.5)
        g = [ground(s1), ground(s2)]; check(f'{p.name} drops 13 diamonds, both servers see them once', g == [13, 13] and held(p) == 0, f'ground {g}, {p.name} {held(p)}')
        at = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', q.server('data get entity @e[type=minecraft:item,x=8,y=100,z=14,distance=..8,limit=1,sort=nearest] Pos'))
        if at: q.server(f'tp {q.name} {at[1]} {at[2]} {at[3]}')
        until(lambda: held(q) == 13, 6); time.sleep(1)
        g = [ground(s1), ground(s2)]; check(f'{q.name} picks them up on the other server', held(q) == 13 and g == [0, 0] and held(p) == 0, f'{q.name} {held(q)}, {p.name} {held(p)}, ground {g}')

def blocks():
    print('placing and breaking blocks by hand:')
    s1('tp alice 20.5 100 20.5'); s2('tp bob 22.5 100 20.5'); time.sleep(1) # nobody stands where a block goes
    for i, (p, other) in enumerate(((alice, s2), (bob, s1))):
        clean(); p.server(f'gamemode survival {p.name}'); p.server(f'tp {p.name} 8.5 100 8.5'); time.sleep(1.5)
        p.server(f'item replace entity {p.name} weapon.mainhand with minecraft:dirt 5'); time.sleep(0.5); x = 10; z = 8 + i * 2
        p.do(f'!use {x} 99 {z}')
        ok = until(lambda: all('passed' in s(f'execute if block {x} 100 {z} minecraft:dirt') for s in (s1, s2)))
        check(f'{p.name} places dirt, seen on both servers', ok); time.sleep(0.5); check(f'{p.name} used one of 5', held(p, 'dirt') == 4, held(p, 'dirt'))
        p.server(f'gamemode creative {p.name}'); time.sleep(0.5); p.do(f'!dig {x} 100 {z}')
        ok = until(lambda: all('passed' in s(f'execute if block {x} 100 {z} minecraft:air') for s in (s1, s2))); check(f'{p.name} breaks it, gone on both servers', ok)
        p.server(f'gamemode survival {p.name}')

def death():
    print('death and respawn:')
    for p, q in ((alice, bob), (bob, alice)):
        clean(); p.server(f'tp {p.name} 14.5 100 14.5'); q.server(f'tp {q.name} 28.5 100 4.5'); time.sleep(1.5)
        p.server(f'give {p.name} minecraft:diamond 17'); time.sleep(0.5); n = len(p.lines); q.server(f'kill {p.name}'); time.sleep(2)
        check(f'{p.name} dies by a command from the other server', p.wait('HEALTH 0', 5, n) or p.wait('HEALTH -', 1, n), p.lines[-3:])
        g = [ground(s1), ground(s2)]; check(f"{p.name}'s 17 diamonds lie on the ground once", g == [17, 17] and held(p) == 0, f'ground {g}, held {held(p)}')
        n = len(p.lines); p.do('!respawn'); check(f'{p.name} respawns', p.wait('RESPAWN', 6, n)); time.sleep(1)
        ok = until(lambda: all('passed' in s(f'execute if entity {p.name}').replace('Test passed', 'passed') for s in (s1, s2))); check(f'both servers know {p.name} again', ok)
        p.server(f'tp {p.name} 8.5 100 8.5'); p.server(f'effect give {p.name} minecraft:saturation 9999 1 true'); time.sleep(1)

def worlds():
    print('nether and end:')
    for dim in ('the_nether', 'the_end'):
        d = f'execute in minecraft:{dim} run '
        for s in (s1, s2): s(d + 'forceload add 0 0 31 31')
        time.sleep(4); s1(d + 'fill 0 99 0 20 99 20 minecraft:stone'); s1(d + 'fill 0 100 0 20 104 20 minecraft:air'); time.sleep(1)
        for i, (p, other) in enumerate(((alice, s2), (bob, s1))):
            p.server(d + f'tp {p.name} {6 + 3 * i}.5 100 8.5'); time.sleep(3)
            where = p.server(f'data get entity {p.name} Dimension'); check(f'{p.name} is in {dim}', dim in where, where)
            where = other(f'data get entity {p.name} Dimension'); check(f'the other server has {p.name} in {dim}', dim in where, where)
            p.server(f'item replace entity {p.name} weapon.mainhand with minecraft:dirt 5'); time.sleep(0.5); p.do(f'!use {6 + 3 * i} 99 11')
            ok = until(lambda: all('passed' in s(d + f'execute if block {6 + 3 * i} 100 11 minecraft:dirt') for s in (s1, s2))); check(f'{p.name} places a block in {dim}, seen on both', ok)
        n = len(bob.lines); s1(d + 'summon minecraft:cow 8 100 10 {Tags:["mpdim"],NoAI:1b}')
        check(f'a cow summoned in {dim} on s1 is there on s2', until(lambda: 'passed' in s2(d + 'execute if entity @e[tag=mpdim]')))
        s2(d + 'kill @e[tag=mpdim]'); check(f'killed on s2, gone on s1', until(lambda: 'passed' in s1(d + 'execute unless entity @e[tag=mpdim]')))
    for p in (alice, bob):
        p.server(f'execute in minecraft:overworld run tp {p.name} 8.5 100 8.5'); time.sleep(2)
        check(f'{p.name} is back in the overworld on both', all('overworld' in s(f'data get entity {p.name} Dimension') for s in (s1, s2)))

def jockeys():
    """Animals that ride each other, near the border of both servers, while players keep changing worlds: a server must never build a circle of riders."""
    print('riding animals and world changes:')
    J = {'the_nether': ('hoglin', 'piglin'), 'the_end': ('chicken', 'zombie'), 'overworld': ('spider', 'skeleton')}
    for d in ('the_nether', 'the_end'):
        for s in (s1, s2): s(f'execute in minecraft:{d} run forceload add 0 0 31 31')
    time.sleep(4)
    for d in ('the_nether', 'the_end'): s1(f'execute in minecraft:{d} run fill 0 99 0 31 99 31 minecraft:stone'); s1(f'execute in minecraft:{d} run fill 0 100 0 31 103 31 minecraft:air')
    for rep in range(int(os.environ.get('REP', '3'))):
        for d, (a, b) in J.items():
            e = f'execute in minecraft:{d} run '
            alice.server(e + 'tp alice 4.5 100 8.5'); bob.server(e + 'tp bob 27.5 100 8.5'); time.sleep(1.5)
            for i in range(6):
                (s1, s2)[i % 2](e + f'summon minecraft:{a} {10 + 2 * i}.5 100 {4 + 4 * i % 24}.5 {{Tags:["mpjock"],PersistenceRequired:1b,Passengers:[{{id:"minecraft:{b}",PersistenceRequired:1b,Tags:["mpjock"],Passengers:[{{id:"minecraft:silverfish",PersistenceRequired:1b,Tags:["mpjock"]}}]}}]}}')
            for x in (6, 26, 15, 40, 2):
                (s1, s2)[x % 2](e + f'execute as @e[tag=mpjock,type=minecraft:{a}] at @s run tp @s {x}.5 100 ~'); time.sleep(0.4)
            alice.server(e + 'tp alice 27.5 100 24.5'); bob.server(e + 'tp bob 4.5 100 24.5'); time.sleep(1)
        # the same in ground that nobody keeps loaded: it is unloaded with the riders on it when the players leave, and loaded again in the next round
        for d, (a, b) in J.items():
            e = f'execute in minecraft:{d} run '
            alice.server(e + 'tp alice -60.5 120 40.5'); bob.server(e + 'tp bob -28.5 120 40.5'); time.sleep(2.5)
            for s in (s1, s2): s(e + 'fill -72 119 30 -16 119 50 minecraft:stone')
            for i in range(6):
                (s1, s2)[i % 2](e + f'summon minecraft:{a} {-66 + 8 * i}.5 120 {34 + 2 * i}.5 {{Tags:["mpjock"],PersistenceRequired:1b,Passengers:[{{id:"minecraft:{b}",PersistenceRequired:1b,Tags:["mpjock"]}}]}}')
            alice.server(e + 'tp alice -28.5 120 46.5'); bob.server(e + 'tp bob -60.5 120 46.5'); time.sleep(1 + rep % 3)
            if rep % 2: alice.server(e + 'tp alice 400.5 120 40.5'); time.sleep(1.5)
        ok = True
        for s in (s1, s2):
            try: ok = ok and 'players online' in s('list')
            except Exception as x: ok = False
        if not check(f'round {rep + 1}: both servers still run', ok): break
        for s in (s1, s2):
            for d in J: s(f'execute in minecraft:{d} run kill @e[tag=mpjock,limit=40]')
    for p in (alice, bob): p.server(f'execute in minecraft:overworld run tp {p.name} 8.5 100 8.5')
    time.sleep(2)

def bans():
    print('ban, pardon, whitelist, op:')
    s1('ban mallory test'); check('ban on s1 is known on s2', until(lambda: 'mallory' in s2('banlist players').lower()), s2('banlist players')[:120])
    r = s2('pardon mallory'); check('pardon on s2 works', 'nbanned' in r, r[:160])
    check('pardon on s2 is known on s1', until(lambda: 'mallory' not in s1('banlist players').lower()), s1('banlist players')[:120])
    s2('ban-ip 203.0.113.7'); check('IP ban on s2 is known on s1', until(lambda: '203.0.113.7' in s1('banlist ips')), s1('banlist ips')[:120])
    s1('pardon-ip 203.0.113.7'); check('IP pardon on s1 is known on s2', until(lambda: '203.0.113.7' not in s2('banlist ips')), s2('banlist ips')[:120])
    s1('whitelist add mallory'); check('whitelist entry of s1 is on s2', until(lambda: 'mallory' in s2('whitelist list').lower()), s2('whitelist list')[:120])
    s2('whitelist remove mallory'); check('removed on s2, gone on s1', until(lambda: 'mallory' not in s1('whitelist list').lower()), s1('whitelist list')[:120])
    n = len(bob.lines); s1('op bob'); time.sleep(1); bob.do('time query gametime' if 'gametime' in s2('help time') else 'seed'); check('op given on s1 works for bob on s2', bob.wait('CHAT', 5, n), bob.lines[-2:]); s1('deop bob')

def quickquit():
    """shift click and gone: the answer of the other server arrives when the player has left"""
    print('taking items and leaving at once:')
    for p in (alice, bob):
        bad = []
        for round_ in range(5):
            clean(); s1('setblock 9 100 10 minecraft:air'); time.sleep(0.4); s1('setblock 9 100 10 minecraft:chest'); time.sleep(0.5)
            s1('item replace block 9 100 10 container.0 with minecraft:diamond 20'); time.sleep(1); p.server(f'tp {p.name} 8.5 100 8.5'); time.sleep(0.7)
            if not p.open(9, 100, 10): bad.append(f'round {round_}: chest does not open'); continue
            p.do('!click 0 shift'); time.sleep(0.02 * round_); p.p.stdin.close(); p.p.wait(20); time.sleep(3); p.join(); time.sleep(3)
            a, c, g = held(p), chest(s1, 9, 100, 10, slots=9), ground(s1)
            if a + c + g != 20: bad.append(f'round {round_}: {p.name} {a}, chest {c}, ground {g}')
        check(f'20 diamonds stay 20 when {p.name} clicks and leaves', not bad, '; '.join(bad))
        bad = []
        for round_ in range(5):
            clean(); s1('setblock 9 100 10 minecraft:air'); time.sleep(0.4); s1('setblock 9 100 10 minecraft:chest'); time.sleep(0.5)
            p.server(f'tp {p.name} 8.5 100 8.5'); p.server(f'item replace entity {p.name} hotbar.0 with minecraft:diamond 20'); time.sleep(1)
            if not p.open(9, 100, 10): bad.append(f'round {round_}: chest does not open'); continue
            p.do('!click 54 shift'); time.sleep(0.02 * round_); p.p.stdin.close(); p.p.wait(20); time.sleep(3); p.join(); time.sleep(3)
            a, c, g = held(p), chest(s1, 9, 100, 10), ground(s1)
            if a + c + g != 20: bad.append(f'round {round_}: {p.name} {a}, chest {c}, ground {g}')
        check(f'20 diamonds stay 20 when {p.name} puts them in and leaves', not bad, '; '.join(bad))

def hands():
    print('buttons and hits across servers:')
    for i, (p, q) in enumerate(((alice, bob), (bob, alice))):
        clean(); p.server(f'tp {p.name} 8.5 100 8.5'); time.sleep(1); z = 7 + i
        s1(f'setblock 11 100 {z} minecraft:lever[face=floor,powered=false]'); time.sleep(1); p.do(f'!use 11 100 {z}')
        check(f'{p.name} switches a lever, seen on both', until(lambda: all('passed' in s(f'execute if block 11 100 {z} minecraft:lever[powered=true]') for s in (s1, s2))))
        s1(f'setblock 11 100 {z} minecraft:air')
        n = len(p.lines); s1('summon minecraft:cow 10 100 10 {Tags:["mphit"],NoAI:1b,Health:10f}'); ok = p.wait('ENTITY COW', 8, n)
        if check(f'{p.name} sees the cow', ok):
            entity = [l for l in p.lines[n:] if l.startswith('ENTITY COW')][-1].split()[-1]; time.sleep(1); p.do('!attack ' + entity)
            def hp(s): m = re.search(r'data: (-?[\d.]+)f', s('data get entity @e[tag=mphit,limit=1] Health')); return float(m[1]) if m else None
            check(f'{p.name} hits it, both servers see the damage', until(lambda: (hp(s1) or 10) < 10 and (hp(s2) or 10) < 10), f'{hp(s1)} / {hp(s2)}')
        both('kill @e[tag=mphit]'); time.sleep(1)

def ticks():
    print('/tick:')
    if 'nknown' in s1('tick query') or 'ncorrect' in s1('tick query'): print('  --   not in this version'); return
    s1('tick rate 10'); check('rate 10 set on s1 is on s2', until(lambda: '10.0' in s2('tick query')), s2('tick query')[:100])
    s2('tick rate 20'); check('rate 20 set on s2 is on s1', until(lambda: '20.0' in s1('tick query')), s1('tick query')[:100])
    s2('tick freeze'); check('freeze on s2 is on s1', until(lambda: 'frozen' in s1('tick query').lower()), s1('tick query')[:100])
    s1('tick unfreeze'); check('unfreeze on s1 is on s2', until(lambda: 'frozen' not in s2('tick query').lower()), s2('tick query')[:100])

def fireball():
    print('fireballs:')
    for i, (s, o) in enumerate(((s1, s2), (s2, s1))):
        s(f'summon minecraft:small_fireball 4 130 {4 + i} {{Tags:["mpfire{i}"],Motion:[0.05,0.0,0.05],acceleration_power:0.01d}}'); 
        ok = until(lambda: 'passed' in o(f'execute if entity @e[tag=mpfire{i}]'), 5); check(f'a flying fireball of {"s1" if s is s1 else "s2"} is on the other server', ok); time.sleep(2)
        def x(r): m = re.search(r'\[(-?[\d.]+)d', r(f'data get entity @e[tag=mpfire{i},limit=1] Pos')); return float(m[1]) if m else None
        a, b = x(s1), x(s2); check('both have it at the same place', a is not None and b is not None and abs(a - b) < 1.5, f'{a} / {b}'); both(f'kill @e[tag=mpfire{i}]')

def crafter():
    print('crafter:')
    if 'nknown' in s1('setblock 9 100 10 minecraft:crafter') : print('  --   not in this version'); return
    for i, p in enumerate((alice, bob)):
        s1('setblock 9 100 10 minecraft:air'); time.sleep(0.5); s1('setblock 9 100 10 minecraft:crafter'); p.server(f'tp {p.name} 8.5 100 8.5'); time.sleep(1.5)
        if check(f'{p.name} opens the crafter', p.open(9, 100, 10)):
            p.do('!slot 2 off'); time.sleep(1); got = [s('data get block 9 100 10 disabled_slots') for s in (s1, s2)]
            check(f'{p.name} switches slot 2 off on both servers', all('[I; 2]' in g for g in got), got); p.do('!close'); time.sleep(0.5)
    s1('setblock 9 100 10 minecraft:air')

def chat():
    print('chat, /msg and /r across servers:')
    def says(p, command, q, kind, text):
        n = len(q.lines); p.do(command); return q.wait((f'{kind} {text}', f'PLAYERCHAT {text}'), 5, n) # 1.20.1 sends commands as player chat
    last = lambda p: [l for l in p.lines if not l.startswith(('HEALTH', 'SLOT', 'ENTITY'))][-3:]
    check('bob reads the chat of alice', says(alice, '!say open1', bob, 'PLAYERCHAT', 'open1'), last(bob))
    check('alice reads the chat of bob', says(bob, '!say open2', alice, 'PLAYERCHAT', 'open2'), last(alice))
    check('/msg alice -> bob', says(alice, 'msg bob hello1', bob, 'COMMANDCHAT', 'hello1'), last(bob))
    check('bob answers with /r', says(bob, 'r hello2', alice, 'COMMANDCHAT', 'hello2'), last(alice))
    check('alice answers with /reply', says(alice, 'reply hello3', bob, 'COMMANDCHAT', 'hello3'), last(bob))
    for i in range(3): bob.do(f'!say local{i}'); time.sleep(0.6); alice.do(f'!say remote{i}'); time.sleep(0.6)
    check('bob reads mixed messages of both servers', all(bob.wait(f'PLAYERCHAT {w}2', 5) for w in ('local', 'remote')), last(bob))
    bob.quit(); time.sleep(1); n = len(alice.lines); alice.do('r nobody'); time.sleep(1.5)
    check('/r to a player who left says so', any('argument.entity.notfound.player' in l for l in alice.lines[n:]), last(alice))
    bob.join(); time.sleep(3); check('/r works again after he is back', says(alice, 'r back1', bob, 'COMMANDCHAT', 'back1'), last(bob))
    bad = [l for p in (alice, bob) for l in p.lines if l.startswith('BADCHAT')]; check('chat messages are numbered without gaps', not bad, bad[:3])

def tps():
    print('/tps book:')
    s2('op bob'); s1('op alice'); time.sleep(1)
    for p, own, other in ((alice, 's1', 's2'), (bob, 's2', 's1')):
        n = len(p.lines); p.do('tps')
        if not check(f'{p.name} gets the book', p.wait('OPEN', 5, n) and p.wait('CONTENT', 5, n), p.lines[-3:]): continue
        time.sleep(2.5); n = len(p.lines); p.do('!button 2'); time.sleep(1)
        check(f'{p.name} turns to page 2', any(l == 'DATA 1' for l in p.lines[n:]), p.lines[n:][-3:])
        pages = [l for l in p.lines[n:] if l.startswith('SLOT')]
        check('turning the page brings fresh values of both servers', bool(pages) and all(t in pages[-1] for t in ('s1', 's2', 'MSPT', 'RAM')) and 'not responding' not in pages[-1], (pages or ['no update'])[-1][:200])
        if pages: print('       ' + ''.join(re.findall(r"content='([^']*)'", pages[-1])).replace('~', ' ')[:420])
        # a refresh with the very same values (idle server, one decimal) sends no new book: then turn once more
        for _ in range(4):
            time.sleep(2.5); n = len(p.lines); p.do('!button 1'); back = until(lambda: any(l == 'DATA 0' for l in p.lines[n:]), 6); fresh = until(lambda: any(l.startswith('SLOT') for l in p.lines[n:]), 2)
            if fresh or not back: break
            p.do('!button 2')
        check(f'{p.name} turns back, refreshed again', back and fresh, p.lines[n:][-2:])
        n = len(p.lines); p.do('!button 3'); time.sleep(0.7); p.do('!close'); check('the book cannot be taken', held(p, 'written_book') == 0)
        n = len(p.lines); p.do('tps'); p.wait('OPEN', 5, n); time.sleep(0.5); p.do('!click 0'); time.sleep(0.5); p.do('!close'); time.sleep(1); check('nor clicked out by a modified client', held(p, 'written_book') == 0 and ground(p.server, 'written_book') == 0)
        n = len(p.lines); p.do('tps mem'); check('/tps mem still answers as text', p.wait('CHAT', 5, n))
    check('the console gets text', 'TPS' in s1('tps'), s1('tps')[:80]); s2('deop bob'); s1('deop alice')

def owners(p):
    """the chunk owners west to east of the player as its server sees them: aqua its own, red another server's; the player itself is \u25a0, or ? where the container has no such character"""
    n = len(p.lines); p.do('mpmap'); p.wait('CHAT', 5, n); time.sleep(1)
    def runs(c):
        if isinstance(c, str): c = {'text': c}
        for token in c.get('text', '').split():
            if token in '+?\u25a0': yield token, c.get('color')
        for e in c.get('extra', []): yield from runs(e)
    for line in p.lines[n:]:
        if line.startswith('CHAT') and ('\u25a0' in line or '? ' in line): return [color for _, color in runs(json.loads(line[5:]))]
    return []

def passed(s, condition): return 'passed' in s('execute if ' + condition)
def everywhere(condition, seconds=10): return until(lambda: passed(s1, condition) and passed(s2, condition), seconds)
def flat(x):
    s1(f'fill {x - 16} 99 -5 {x - 1} 99 20 minecraft:stone'); s2(f'fill {x} 99 -5 {x + 15} 99 20 minecraft:stone')
    s1(f'fill {x - 16} 100 -5 {x - 1} 106 20 minecraft:air'); s2(f'fill {x} 100 -5 {x + 15} 106 20 minecraft:air'); time.sleep(1); both('kill @e[type=minecraft:item]')

def border():
    """alice and bob each own the chunks around them, side by side; returns the x where bob's begin. None if there is no border"""
    s1('op alice'); s2('op bob'); s1('gamemode creative alice'); s2('gamemode creative bob')
    for base in (1000, 3000, 5000): # the chunks between the two may be shared out like a patchwork: look for a straight border somewhere else then
        s1(f'tp alice {base}.5 100 8.5'); s2(f'tp bob {base + 160}.5 100 8.5'); time.sleep(12) # chunks 58 to 66 and 68 to 76 tick
        s1(f'tp alice {base + 48}.5 100 8.5'); time.sleep(4); s2(f'tp bob {base + 96}.5 100 8.5'); time.sleep(6)
        row = owners(alice); at = [i for i in range(1, len(row)) if row[i - 1:i + 1] == ['aqua', 'red']]
        if len(at) == 1: break
        print('       no straight border at', base, row)
    if not check('the two servers own chunks side by side', len(at) == 1, row): return None
    x = ((base + 48) // 16 - 8 + at[0]) * 16; row = owners(bob); first = (base + 96) // 16 - 8
    check('both agree on the border', len(row) == 17 and [row[x // 16 - 1 - first], row[x // 16 - first]] == ['red', 'aqua'], row); print(f'       border at x={x}')
    flat(x); s1(f'tp alice {x - 12}.5 100 14.5'); s2(f'tp bob {x + 12}.5 100 14.5'); time.sleep(2)
    return x

def machines():
    print('machines across the border of two servers:')
    x = border()
    if x is None: return
    # d = 1: from s1 to s2, d = -1: back. at(n): n blocks behind the border, seen from the side the machine starts on
    for d, s, o, z in ((1, s1, s2, 1), (-1, s2, s1, 8)):
        at = lambda n: x + n if d == 1 else x - 1 - n
        east, way = ('east', 's1 -> s2') if d == 1 else ('west', 's2 -> s1')
        o(f'setblock {at(2)} 100 {z} minecraft:redstone_lamp')
        for n in (-2, -1): s(f'setblock {at(n)} 100 {z} minecraft:redstone_wire')
        for n in (0, 1): o(f'setblock {at(n)} 100 {z} minecraft:redstone_wire')
        time.sleep(0.5); s(f'setblock {at(-3)} 100 {z} minecraft:redstone_block')
        check(f'{way}: a redstone line lights the lamp behind the border', everywhere(f'block {at(2)} 100 {z} minecraft:redstone_lamp[lit=true]'))
        s(f'setblock {at(-3)} 100 {z} minecraft:air'); check(f'{way}: and turns it off', everywhere(f'block {at(2)} 100 {z} minecraft:redstone_lamp[lit=false]'))
        # a repeater faces the side its signal comes from
        s(f'setblock {at(-1)} 100 {z + 1} minecraft:repeater[facing={"west" if d == 1 else "east"}]'); o(f'setblock {at(0)} 100 {z + 1} minecraft:redstone_lamp'); time.sleep(0.5)
        s(f'setblock {at(-2)} 100 {z + 1} minecraft:redstone_block'); check(f'{way}: a repeater at the border', everywhere(f'block {at(0)} 100 {z + 1} minecraft:redstone_lamp[lit=true]'))
        s(f'setblock {at(-2)} 100 {z + 1} minecraft:air'); time.sleep(0.5)
        s(f'setblock {at(-3)} 100 {z + 3} minecraft:sticky_piston[facing={east}]'); s(f'setblock {at(-2)} 100 {z + 3} minecraft:gold_block'); s(f'setblock {at(-1)} 100 {z + 3} minecraft:diamond_block'); time.sleep(0.5)
        s(f'setblock {at(-3)} 101 {z + 3} minecraft:redstone_block')
        check(f'{way}: a piston pushes a block over the border', everywhere(f'block {at(0)} 100 {z + 3} minecraft:diamond_block') and everywhere(f'block {at(-1)} 100 {z + 3} minecraft:gold_block'))
        s(f'setblock {at(-3)} 101 {z + 3} minecraft:air'); check(f'{way}: the sticky piston takes back the one block it holds', everywhere(f'block {at(-2)} 100 {z + 3} minecraft:gold_block') and everywhere(f'block {at(0)} 100 {z + 3} minecraft:diamond_block'), [[b for n in range(-3, 2) for b in ('sticky_piston', 'piston_head', 'moving_piston', 'gold_block', 'diamond_block', 'air') if passed(t, f'block {at(n)} 100 {z + 3} minecraft:{b}')] for t in (s1, s2)])
        s(f'setblock {at(-2)} 100 {z + 5} minecraft:water'); check(f'{way}: water flows over the border', everywhere(f'block {at(2)} 100 {z + 5} minecraft:water', 20)); s(f'setblock {at(-2)} 100 {z + 5} minecraft:air')
        check(f'{way}: and dries up again', everywhere(f'block {at(2)} 100 {z + 5} minecraft:air', 20))
    flat(x); print('hoppers across the border:')
    for d, s, o, z in ((1, s1, s2, 2), (-1, s2, s1, 6)):
        at = lambda n: x + n if d == 1 else x - 1 - n
        east, way = ('east', 's1 -> s2') if d == 1 else ('west', 's2 -> s1')
        o(f'setblock {at(0)} 100 {z} minecraft:chest'); s(f'setblock {at(-1)} 101 {z} minecraft:chest'); s(f'item replace block {at(-1)} 101 {z} container.0 with minecraft:diamond 20'); time.sleep(0.5)
        s(f'setblock {at(-1)} 100 {z} minecraft:hopper[facing={east}]')
        until(lambda: chest(s1, at(0), 100, z) == 20 == chest(s2, at(0), 100, z), 25); time.sleep(1)
        got = [chest(s1, at(0), 100, z), chest(s2, at(0), 100, z), chest(s1, at(-1), 101, z), chest(s1, at(-1), 100, z, slots=5), ground(s1)]
        check(f'{way}: a hopper pushes 20 diamonds into the chest behind the border', got == [20, 20, 0, 0, 0], f'target s1/s2, source, hopper, ground: {got}')
    # a double chest with one half on each server, a hopper under one half
    for z, half in ((10, 's1'), (13, 's2')):
        s1(f'setblock {x - 1} 101 {z} minecraft:chest[facing=north,type=left]')
        everywhere(f'block {x - 1} 101 {z} minecraft:chest')  # a half that does not see the other one stays a single chest
        s2(f'setblock {x} 101 {z} minecraft:chest[facing=north,type=right]'); time.sleep(1)
        shape = [passed(s, f'block {x - 1} 101 {z} minecraft:chest[type=left]') and passed(s, f'block {x} 101 {z} minecraft:chest[type=right]') for s in (s1, s2)]
        if not check('a double chest stands on the border', all(shape), shape): continue
        s1(f'item replace block {x - 1} 101 {z} container.0 with minecraft:diamond 9'); s2(f'item replace block {x} 101 {z} container.0 with minecraft:diamond 11'); time.sleep(1)
        s, hx = (s1, x - 1) if half == 's1' else (s2, x); s(f'setblock {hx} 99 {z} minecraft:chest'); s(f'setblock {hx} 100 {z} minecraft:hopper[facing=down]')
        until(lambda: chest(s1, hx, 99, z) == 20 == chest(s2, hx, 99, z), 40); time.sleep(1)
        got = [chest(s1, hx, 99, z), chest(s2, hx, 99, z), chest(s1, x - 1, 101, z), chest(s1, x, 101, z), chest(s1, hx, 100, z, slots=5), ground(s1)]
        check(f'a hopper under the half of {half} empties the whole double chest', got == [20, 20, 0, 0, 0, 0], f'target s1/s2, halves, hopper, ground: {got}')
    flat(x)

def place(s, who):
    m = re.search(r'\[(-?[\d.]+)d, ', s(f'data get entity {who if who in ("alice", "bob") else f"@e[tag={who},limit=1]"} Pos')); return float(m[1]) if m else None
def count(s, tag):
    s('scoreboard objectives add mpcount dummy'); s(f'execute store result score {tag} mpcount if entity @e[tag={tag}]')
    m = re.search(r'has (\d+)', s(f'scoreboard players get {tag} mpcount')); return int(m[1]) if m else 0

def vehicles():
    print('riding across the border of two servers:')
    x = border()
    if x is None: return
    s1(f'summon minecraft:oak_boat {x - 14} 103 14 {{Tags:["mpprobe"]}}'); time.sleep(0.5); boat = 'oak_boat' if passed(s1, 'entity @e[tag=mpprobe]') else 'boat'; both('kill @e[tag=mpprobe]')
    for z in (2, 5, 8):
        for s, a, b in ((s1, x - 14, x - 1), (s2, x, x + 13)):
            s(f'fill {a} 99 {z} {b} 99 {z} minecraft:redstone_block'); s(f'fill {a} 100 {z} {b} 100 {z} minecraft:powered_rail[shape=east_west,powered=true]')
        for s, a in ((s1, x - 15), (s2, x + 14)): s(f'setblock {a} 100 {z} minecraft:stone')
    time.sleep(1); i = 0
    for d, s, o, p in ((1, s1, s2, alice), (-1, s2, s1, bob)):
        way = 's1 -> s2' if d == 1 else 's2 -> s1'; start = x - 8 if d == 1 else x + 7; over = lambda v: v is not None and (v > x + 3 if d == 1 else v < x - 3)
        for z, kind, what in ((2, 'minecart', 'an empty minecart'), (5, 'chest_minecart', 'a chest minecart'), (8, 'minecart', 'a minecart with a pig')):
            i += 1; tag = f'mpcart{i}'; extra = ',Passengers:[{id:"minecraft:pig",Tags:["mppig%d"]}]' % i if 'pig' in what else ''
            s(f'summon minecraft:{kind} {start}.5 100.1 {z}.5 {{Tags:["{tag}"],Motion:[{0.4 * d},0.0,0.0]{extra}}}')
            if 'chest' in what: s(f'item replace entity @e[tag={tag}] container.3 with minecraft:diamond 6')
            seen = [False, False]; end = time.time() + 12
            while time.time() < end and not all(seen):
                for k, t in enumerate((s1, s2)): seen[k] = seen[k] or over(place(t, tag))
            time.sleep(1); n = [count(s1, tag), count(s2, tag)]
            check(f'{way}: {what} rolls over the border', all(seen) and n == [1, 1], f'over the border on s1/s2: {seen}, there {n} times, at {place(s1, tag)} / {place(s2, tag)}')
            if extra: got = [t(f'data get entity @e[tag={tag},limit=1] Passengers[0].Tags') for t in (s1, s2)]; check(f'{way}: the pig still sits in it', all('mppig' in g for g in got) and [count(s1, f'mppig{i}'), count(s2, f'mppig{i}')] == [1, 1], got)
            if 'chest' in what: got = [t(f'data get entity @e[tag={tag},limit=1] Items') for t in (s1, s2)]; check(f'{way}: with its 6 diamonds', all('diamond' in g and re.search(r'ount: 6', g) for g in got), got)
            both(f'kill @e[tag=mppig{i}]'); both(f'kill @e[tag={tag}]'); time.sleep(0.5); both('kill @e[type=minecraft:item]')
        # a player in a minecart: the server moves it, the owner of the cart changes on the way
        tag = f'mpride{i}'; riding = lambda t, w: w in t(f'data get entity {p.name} RootVehicle.Entity.Tags'); state = lambda: [t(f'data get entity {p.name} RootVehicle')[:140] for t in (s1, s2)]
        p.server(f'gamemode survival {p.name}'); p.server(f'tp {p.name} {start}.5 100 3.5'); time.sleep(1); n = len(p.lines); s(f'summon minecraft:minecart {start}.5 100.1 2.5 {{Tags:["{tag}"]}}')
        if check(f'{p.name} sees the minecart', p.wait('ENTITY MINECART', 8, n)):
            entity = [l for l in p.lines[n:] if l.startswith('ENTITY MINECART')][-1].split()[-1]; time.sleep(0.7); p.do('!interact ' + entity)
            check(f'{p.name} gets in by hand', until(lambda: riding(p.server, tag), 5), state())
            s(f'data modify entity @e[tag={tag},limit=1] Motion set value [{0.4 * d}d,0.0d,0.0d]')
            ok = until(lambda: over(place(s1, p.name)) and over(place(s2, p.name)), 12); check(f'{way}: {p.name} rides over the border', ok, f'{place(s1, p.name)} / {place(s2, p.name)}, cart {place(s1, tag)} / {place(s2, tag)}')
            check(f'{p.name} still sits in it, one cart on each server', riding(p.server, tag) and [count(s1, tag), count(s2, tag)] == [1, 1], state())
            p.do('!sneak'); check(f'{p.name} gets out', until(lambda: not riding(p.server, tag), 5))
        both(f'kill @e[tag={tag}]'); time.sleep(3.5) # nobody gets in again within 3 seconds after getting out
        # a boat: the client steers it
        tag = f'mpboat{i}'; side = 11 if d == 1 else 13; p.server(f'tp {p.name} {start}.5 100 {side + 1}.5'); time.sleep(1); n = len(p.lines); s(f'summon minecraft:{boat} {start}.5 100 {side}.5 {{Tags:["{tag}"]}}')
        if check(f'{p.name} sees the boat', until(lambda: any(l.startswith('ENTITY') and 'BOAT' in l for l in p.lines[n:]), 8)):
            entity = [l for l in p.lines[n:] if l.startswith('ENTITY') and 'BOAT' in l][-1].split()[-1]; time.sleep(0.7); p.do('!interact ' + entity)
            check(f'{p.name} gets into the boat', until(lambda: riding(p.server, tag), 5), state())
            for step in range(1, 57): p.do(f'!vehicle {start + 0.5 + d * step * 0.25:.2f} 100 {side}.5'); time.sleep(0.05)
            goal = start + 0.5 + d * 14; near = lambda v: v is not None and abs(v - goal) < 1
            ok = until(lambda: all(near(place(t, w)) for t in (s1, s2) for w in (tag, p.name)), 5)
            check(f'{way}: {p.name} rows over the border, boat and player on both servers', ok, f'goal {goal}, boat {place(s1, tag)} / {place(s2, tag)}, player {place(s1, p.name)} / {place(s2, p.name)}')
            check(f'{p.name} still sits in the boat, one boat on each server', riding(p.server, tag) and [count(s1, tag), count(s2, tag)] == [1, 1], [count(s1, tag), count(s2, tag), state()])
            p.do('!sneak'); check(f'{p.name} gets out of the boat', until(lambda: not riding(p.server, tag), 5))
        both(f'kill @e[tag={tag}]'); p.server(f'gamemode creative {p.name}'); p.server(f'tp {p.name} {x - 12 if d == 1 else x + 12}.5 100 14.5'); time.sleep(1)

def portals():
    print('portals:')
    over, nether = 'execute in minecraft:overworld run ', 'execute in minecraft:the_nether run '
    dims = lambda p: [t(f'data get entity {p.name} Dimension') for t in (s1, s2)]; both_in = lambda p, dim: all(dim in g for g in dims(p))
    for i, (p, q, o) in enumerate(((alice, bob, s2), (bob, alice, s1))):
        # the portal stands in a chunk of the other server: q is there first
        s = p.server; x = 3000 + 800 * i; o(f'gamemode creative {q.name}'); s(f'gamemode creative {p.name}'); o(over + f'tp {q.name} {x}.5 100 12.5'); time.sleep(8)
        o(f'fill {x - 8} 99 0 {x + 8} 99 15 minecraft:stone'); o(f'fill {x - 8} 100 0 {x + 8} 106 15 minecraft:air')
        o(f'fill {x - 1} 100 5 {x + 2} 104 5 minecraft:obsidian'); o(f'fill {x} 101 5 {x + 1} 103 5 minecraft:nether_portal[axis=x]'); time.sleep(1)
        s(over + f'tp {p.name} {x}.5 100 8.5'); time.sleep(5); s(f'tp {p.name} {x}.5 101 5.5'); time.sleep(0.3); p.do(f'!move {x}.6 101 5.5')
        if check(f'{p.name} goes through a portal in a chunk of the other server', until(lambda: both_in(p, 'the_nether'), 25), dims(p)):
            time.sleep(3); m = re.findall(r'(-?[\d.]+)d', s(f'data get entity {p.name} Pos')); bx, by, bz = (int(float(v) // 1) for v in m)
            gates = lambda t: [(bx + a, bz + b) for a in (-1, 0, 1) for b in (-1, 0, 1) if 'passed' in t(nether + f'execute if block {bx + a} {by} {bz + b} minecraft:nether_portal')]
            check(f'{p.name} arrives at a portal', bool(gates(s)), (bx, by, bz)); o(nether + f'forceload add {bx - 16} {bz - 16} {bx + 16} {bz + 16}'); check('the other server has the new portal too', until(lambda: gates(o), 15), (bx, by, bz))
            if gates(s): # out and in again, the way home
                gx, gz = gates(s)[0]; s(nether + f'tp {p.name} {gx + 0.5} {by + 30} {gz + 0.5}'); time.sleep(17); s(nether + f'tp {p.name} {gx + 0.5} {by} {gz + 0.5}'); time.sleep(0.3); p.do(f'!move {gx + 0.6:.1f} {by} {gz + 0.5}')
                check(f'{p.name} comes home through it', until(lambda: both_in(p, 'overworld'), 25), [dims(p), 'portal there on its server/the other', gates(s), gates(o)]); back = place(s, p.name); check('to the portal it came from', back is not None and abs(back - x) < 4, f'{back} instead of {x}')
        # a cow on its own
        s(over + f'tp {p.name} {x + 5}.5 100 12.5'); time.sleep(3); tag = f'mpcow{i}'; s(over + f'summon minecraft:cow {x + 1}.0 101 5.5 {{Tags:["{tag}"],PersistenceRequired:1b}}'); time.sleep(1)
        here = lambda t, where, at: 'passed' in t(where + f'execute positioned {at} 80 0 if entity @e[tag={tag},distance=..150]')
        check('a cow in the portal leaves the overworld on both servers', until(lambda: not here(s1, over, x) and not here(s2, over, x), 25), [count(s1, tag), count(s2, tag)])
        check('and is in the nether once', until(lambda: here(s1, nether, x // 8) or here(s2, nether, x // 8), 10) and max(count(s1, tag), count(s2, tag)) == 1, [count(s1, tag), count(s2, tag)])
        # the end portal
        o(over + f'setblock {x - 5} 100 3 minecraft:end_portal'); time.sleep(1); s(f'tp {p.name} {x - 5}.5 100 3.5'); time.sleep(0.3); p.do(f'!move {x - 5}.6 100 3.5')
        check(f'{p.name} goes through an end portal', until(lambda: both_in(p, 'the_end'), 15), dims(p)); o(over + f'setblock {x - 5} 100 3 minecraft:air'); s(over + f'tp {p.name} {x}.5 100 12.5')
        check(f'{p.name} is back in the overworld', until(lambda: both_in(p, 'overworld'), 10), dims(p)); both(f'kill @e[tag={tag}]')

def sprint():
    print('/tick sprint:')
    if 'nknown' in s1('tick query') or 'ncorrect' in s1('tick query'): print('  --   not in this version'); return
    now = lambda s: int(re.findall(r'\d+', s('time query gametime'))[-1]); runs = lambda s: 'sprint' in s('tick query').lower()
    for s, o, name in ((s1, s2, 's1'), (s2, s1, 's2')):
        a = [now(s1), now(s2)]; begin = time.time(); s('tick sprint 4000'); time.sleep(0.3); other = runs(o); until(lambda: not runs(s1) and not runs(s2), 90); took = time.time() - begin; b = [now(s1), now(s2)]
        check(f'a sprint of 4000 ticks started on {name} runs on both servers', other and all(4000 <= after - before <= 4000 + took * 20 + 60 for before, after in zip(a, b)) and abs(b[0] - b[1]) < 60, f'the other one sprints: {other}, {a} -> {b} in {took:.1f} s')
    s1('tick sprint 720000'); time.sleep(1); s2('tick sprint stop'); check('a sprint is stopped from the other server', until(lambda: not runs(s1) and not runs(s2), 5), s1('tick query')[:80])

def restart():
    """a plugin appears in the folder of the master: operators are told in the chat, on both servers, once"""
    print('restart message:')
    folder = os.path.join(os.path.dirname(os.path.realpath(out)), 'master/synced-server-files/plugins'); jar = folder + '/RestartMessage.jar'
    said = lambda p: [l for l in p.lines if 'needs a restart' in l]
    s1('op alice'); s2('deop bob'); os.makedirs(folder, exist_ok=True)
    open(jar, 'wb').write(b'not loaded before a restart')
    check('the operator on s1 is told which server and which plugin', until(lambda: said(alice), 60) and 's1' in said(alice)[0] and 'RestartMessage' in said(alice)[0], (said(alice) or alice.lines)[-2:])
    time.sleep(35); check('only once', len(said(alice)) == 1, said(alice)); check('a player who is no operator is not told', not said(bob), said(bob))
    s2('op bob'); check('someone who becomes operator later is told as well', until(lambda: said(bob), 40) and 's2' in said(bob)[0], (said(bob) or bob.lines)[-2:])
    os.replace(jar, os.path.dirname(folder) + '/../RestartMessage.gone'); time.sleep(50); bob.quit(); n = len(alice.lines); bob.join(); time.sleep(25)
    check('nothing more once the plugins are as before', not said(bob) and len(said(alice)) == 1, said(bob) + said(alice)); s1('deop alice'); s2('deop bob')

def switching():
    """bob changes between the servers with /server of Velocity while he plays: nothing of his gets lost or doubled"""
    print('changing servers with /server:'); clean(); s1('tp alice 20.5 100 20.5'); s2('tp bob 6.5 100 20.5'); s2('give bob minecraft:diamond 20'); time.sleep(2); times = []; both('tag @a remove mpcount')
    for i in range(8):
        old, new, name = ((s2, s1, 's1'), (s1, s2, 's2'))[i % 2]; n = len(bob.lines); begin = time.time(); bob.do(f'server {name}')
        if i > 1: time.sleep(0.03 * i); bob.do('!drop')
        moved = until(lambda: 'bob' in new('data get entity bob Health') and 'Tried to' not in ''.join(bob.lines[n:]) and new('tag bob add mpcount').startswith('Added'), 12); times.append(round(time.time() - begin, 1)); bob.server = new; new('tag bob remove mpcount')
        refused = [l for l in bob.lines[n:] if 'DISCONNECTED' in l or 'Unable to connect' in l]
        if not check(f'change {i + 1} to {name}', moved and not refused and bob.p.poll() is None, refused or bob.lines[n:][-3:]): return
        time.sleep(1.5); lying = ground(s1); check('20 diamonds stay 20', held(bob) + lying == 20 and ground(s2) == lying, f'{held(bob)} held, {lying} and {ground(s2)} on the ground')
    print('       seconds:', times)
    alice.do('!say after'); check('chat goes on', bob.wait(('PLAYERCHAT after', 'CHAT after'), 5), bob.lines[-3:])

def stopping():
    """s2 stops while bob is on it and alice on s1: bob goes on to s1 with his things, s2 saves its worlds"""
    print('stopping a server with players on it:'); clean(); s2('give bob minecraft:diamond 7')
    s2('tp bob 1008.5 100 1008.5'); time.sleep(6)
    check('bob builds far away from alice', 'Changed' in until(lambda: (lambda r: r if 'Changed' in r else '')(s2('setblock 1008 100 1010 minecraft:gold_block')), 20))
    n = len(bob.lines); subprocess.run(['docker', 'stop', '-t', '60', 'mpc-test-s2'], capture_output=True); log = subprocess.run(['docker', 'logs', 'mpc-test-s2'], capture_output=True, text=True); log = log.stdout + log.stderr
    check('s2 saves its worlds', 'Saving worlds' in log and 'Exception stopping' not in log, log[-300:])
    s1('forceload add 1008 1010'); check('the last block is on s1', until(lambda: 'passed' in s1('execute if block 1008 100 1010 minecraft:gold_block'), 20)); check('alice is still online', 'alice' in s1('list'), s1('list'))
    check('bob is told that he is moved', any('you are moved to s1' in l for l in bob.lines[n:]), bob.lines[n:][-3:])
    check('bob plays on on s1', bob.p.poll() is None and not any(l.startswith('DISCONNECTED') for l in bob.lines[n:]) and until(lambda: 'bob' in s1('list'), 10), bob.lines[n:][-3:])
    items = re.search(r'(\d+) (?:matching )?item', s1('clear bob minecraft:diamond 0')); check('with everything he had', items and items[1] == '7', s1('clear bob minecraft:diamond 0'))
    where = [float(x) for x in re.findall(r'(-?\d+\.\d+)d', s1('data get entity bob Pos'))]; check('and in the same place', len(where) == 3 and abs(where[0] - 1008.5) < 2 and abs(where[2] - 1008.5) < 2, where)
    alice.do('!say still'); check('and reads the chat', bob.wait(('PLAYERCHAT still', 'CHAT still'), 5, n), bob.lines[n:][-3:])

ALL = [chat, tps, chests, rush, cursor, quickquit, hop, drops, blocks, hands, crafter, death, worlds, ticks, fireball, bans, machines, vehicles, jockeys, portals, sprint, switching, restart, stopping]
try:
    for f in ALL:
        if only and f.__name__ not in only: continue
        try: f()
        except Exception as e: check(f'{f.__name__} runs to its end', False, f'{type(e).__name__}: {e}')
finally:
    for p in (alice, bob):
        try: p.quit()
        except Exception: subprocess.run(['docker', 'stop', '-t', '3', 'mpc-test-' + p.name], capture_output=True)
print('PLAYER ACTIONS TEST PASSED' if not failed else f'PLAYER ACTIONS TEST FAILED ({len(failed)})')
sys.exit(1 if failed else 0)
