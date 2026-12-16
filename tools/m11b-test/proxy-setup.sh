#!/bin/bash
# usage: proxy-setup.sh <testdir> <velocity-dir>  - Velocity in offline mode with modern forwarding to s1 and s2
# (velocity-dir holds velocity.jar and the velocity.toml and forwarding.secret of a first start), and the same
# secret in the servers' paper-global.yml. Run before cluster.sh (the servers read the secret at start).
T=$1; VEL=$2
SECRET=$(cat "$VEL/forwarding.secret") || exit 1
python3 -I - "$VEL/velocity.toml" <<'EOF'
import re, sys
p = sys.argv[1]; t = open(p).read()
t = re.sub(r'(?m)^online-mode = .*', 'online-mode = false', t)
t = re.sub(r'(?m)^player-info-forwarding-mode = .*', 'player-info-forwarding-mode = "MODERN"', t)
t = re.sub(r'(?ms)^\[servers\].*?(?=^\[advanced\])',
    '[servers]\ns1 = "mpc-test-s1:25565"\ns2 = "mpc-test-s2:25565"\ntry = [\n    "s1"\n]\n\n[forced-hosts]\n"s2.mpc-test" = [\n    "s2"\n]\n\n', t)
open(p, 'w').write(t)
EOF
for s in s1 s2; do
  python3 -I - "$T/$s/config/paper-global.yml" "$SECRET" <<'EOF'
import re, sys
p, secret = sys.argv[1], sys.argv[2]; t = open(p).read()
t = re.sub(r"(?m)^(  velocity:\n    enabled: ).*\n(    online-mode: ).*\n(    secret: ).*",
           lambda m: f"{m.group(1)}true\n{m.group(2)}false\n{m.group(3)}'{secret}'", t)
open(p, 'w').write(t)
EOF
  grep -A3 "^  velocity:" "$T/$s/config/paper-global.yml" | grep -c "enabled: true" >/dev/null || { echo "no velocity section in $s"; exit 1; }
done
echo "proxy set up: $(grep -cE '^s[12] = ' "$VEL/velocity.toml") servers in velocity.toml"
