#!/bin/bash
# Epic OS · runs once inside the new system during installation.
# Puts the show box, Node.js and the first-boot services in place. The network and certificates
# are set on first boot, on the real hardware.
set -eux
D=/opt/epic-os

# 1 · Firewall and show clock packages. Online: from the Ubuntu mirror. Offline: from the copies on the stick.
echo "deb [trusted=yes] file:$D/debs ./" > /etc/apt/sources.list.d/epic-os-local.list
apt-get update || true
apt-get install -y --no-install-recommends nftables chrony || echo "WARN: nftables/chrony not installed; first boot will report it"
rm -f /etc/apt/sources.list.d/epic-os-local.list

# 2 · Node.js (official build, carried on the stick)
mkdir -p /opt/node
tar -xJf "$D/node.tar.xz" -C /opt/node --strip-components=1
ln -sf /opt/node/bin/node /usr/bin/node

# 3 · The show box and the Desk, owned by the user "show" (no login)
id show >/dev/null 2>&1 || useradd --create-home --shell /usr/sbin/nologin show
cp -a "$D/directors-desk" /home/show/directors-desk
cp -a "$D/directors-desk/showbox" /home/show/showbox
chown -R show:show /home/show
chmod 750 /home/show

# 4 · Epic OS tools and services
install -m 755 "$D/bin/epic-os-network"    /usr/local/sbin/epic-os-network
install -m 755 "$D/bin/epic-os-firstboot"  /usr/local/sbin/epic-os-firstboot
install -m 755 "$D/bin/epic-core-password" /usr/local/sbin/epic-core-password
install -d /usr/local/lib/epic-os
install -m 644 "$D/bin/screen.js" /usr/local/lib/epic-os/screen.js
install -m 644 "$D"/systemd/*.service /etc/systemd/system/
install -m 644 "$D/sysctl/20-epic-os.conf" /etc/sysctl.d/20-epic-os.conf
systemctl enable epic-os-firstboot.service epic-os-screen.service
systemctl mask getty@tty1.service autovt@tty1.service

# 5 · The box keeps its own addresses: cloud-init must not rewrite the network
mkdir -p /etc/cloud/cloud.cfg.d
printf 'network: {config: disabled}\n' > /etc/cloud/cloud.cfg.d/99-epic-os.cfg

# 6 · Name, version, login banner, first-login password change
VER=$(cat "$D/VERSION" 2>/dev/null || echo dev)
printf "Epic OS %s (Ubuntu 24.04 LTS)\nDesk commit: %s\n" "$VER" "$(cat "$D/DESK_COMMIT" 2>/dev/null || echo unknown)" > /etc/epic-os-release
printf "\nEpic OS %s · show box\nStatus screen: Alt+F1 · Core password: sudo epic-core-password\n\n" "$VER" > /etc/issue
chage -d 0 director || true
