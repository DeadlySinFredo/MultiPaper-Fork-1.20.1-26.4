"""usage: python3 -I player-actions-test.py <ip s1> <ip s2> <client jdk> <client install dir> <out dir> [checks]
What two players do by hand on two servers of one world: alice on s1, bob on s2 (through Velocity). Items are counted
after every step: none may get lost or appear twice. checks: comma separated, default all. Needs a running cluster
and Velocity as gameplay-test.sh sets them up. Prints PLAYER ACTIONS TEST PASSED/FAILED."""
import os, re, socket, struct, subprocess, sys, threading, time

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
        time.sleep(2.5); n = len(p.lines); p.do('!button 1'); time.sleep(1); check(f'{p.name} turns back, refreshed again', any(l == 'DATA 0' for l in p.lines[n:]) and any(l.startswith('SLOT') for l in p.lines[n:]), p.lines[n:][-2:])
        n = len(p.lines); p.do('!button 3'); time.sleep(0.7); p.do('!close'); check('the book cannot be taken', held(p, 'written_book') == 0)
        n = len(p.lines); p.do('tps'); p.wait('OPEN', 5, n); time.sleep(0.5); p.do('!click 0'); time.sleep(0.5); p.do('!close'); time.sleep(1); check('nor clicked out by a modified client', held(p, 'written_book') == 0 and ground(p.server, 'written_book') == 0)
        n = len(p.lines); p.do('tps mem'); check('/tps mem still answers as text', p.wait('CHAT', 5, n))
    check('the console gets text', 'TPS' in s1('tps'), s1('tps')[:80]); s2('deop bob'); s1('deop alice')

ALL = [chat, tps, chests, rush, cursor, quickquit, hop, drops, blocks, hands, crafter, death, worlds, ticks, fireball, bans]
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
