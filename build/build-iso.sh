#!/bin/bash
# Epic OS · builds the installer ISO (runs on GitHub Actions, ubuntu-24.04).
# Official Ubuntu Server 24.04 LTS ISO (signature + checksum verified), plus:
#   /autoinstall.yaml   the answers to the installer
#   /epic-os/           Node.js, nftables/chrony packages, the Director's Desk + show box, Epic OS services
# Ubuntu's boot loaders are replayed as they are (BIOS + UEFI, Secure Boot keeps working); only the menu title changes.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
DESK_SRC=${DESK_SRC:-$ROOT/payload-src}
VERSION=${VERSION:-dev}
WORK=$ROOT/work; OUT=$ROOT/out
rm -rf "$WORK" "$OUT"; mkdir -p "$WORK/epic-os/debs" "$OUT"
cd "$WORK"

echo "::group::1 · Ubuntu Server 24.04 LTS, verified"
MIRROR=https://releases.ubuntu.com/24.04
UBUNTU_KEY=843938DF228D22F7B3742BC0D94AA3F0EFE21092     # Ubuntu CD Image Automatic Signing Key (2012)
curl -fsSL --retry 5 -o SHA256SUMS     "$MIRROR/SHA256SUMS"
curl -fsSL --retry 5 -o SHA256SUMS.gpg "$MIRROR/SHA256SUMS.gpg"
for _ in 1 2 3 4 5; do gpg --batch --keyserver hkps://keyserver.ubuntu.com --recv-keys "$UBUNTU_KEY" && break; sleep 5; done
gpg --batch --status-fd 1 --verify SHA256SUMS.gpg SHA256SUMS > gpg.status
grep "VALIDSIG.*$UBUNTU_KEY" gpg.status
ISO=$(grep -o 'ubuntu-24\.04[.0-9]*-live-server-amd64\.iso' SHA256SUMS | sort -uV | tail -1)
echo "Base: $ISO"
curl -fL --retry 5 -o "$ISO" "$MIRROR/$ISO"
grep -F "$ISO" SHA256SUMS | sha256sum -c -
echo "::endgroup::"

echo "::group::2 · Node.js LTS"
NODE_BASE=https://nodejs.org/dist/latest-v24.x
curl -fsSL --retry 5 -o node.sums "$NODE_BASE/SHASUMS256.txt"
NODE=$(grep -o 'node-v[0-9.]*-linux-x64\.tar\.xz' node.sums | head -1)
curl -fL --retry 5 -o "$NODE" "$NODE_BASE/$NODE"
grep -F " $NODE" node.sums | sha256sum -c -
cp "$NODE" epic-os/node.tar.xz
echo "::endgroup::"

echo "::group::3 · Firewall + show clock packages (for installing without internet)"
docker run --rm -e HOST_UID="$(id -u)" -v "$WORK/epic-os/debs:/debs" ubuntu:24.04 bash -c '
  set -e; apt-get update -qq
  apt-get install -y -qq --download-only --no-install-recommends nftables chrony
  cp /var/cache/apt/archives/*.deb /debs/; chown -R "$HOST_UID" /debs'
(cd epic-os/debs && dpkg-scanpackages --multiversion . /dev/null > Packages && ls)
echo "::endgroup::"

echo "::group::4 · Director's Desk + show box + Epic OS"
cp -a "$DESK_SRC" epic-os/directors-desk
(cd "$DESK_SRC" && git rev-parse --short HEAD) > epic-os/DESK_COMMIT 2>/dev/null || echo unknown > epic-os/DESK_COMMIT
rm -rf epic-os/directors-desk/.git epic-os/directors-desk/.github
test -f epic-os/directors-desk/showbox/server.js
APK=${APK:-$ROOT/apk/crew-radio.apk}                # Crew Radio for Android, served by the box on port 8080
if [ -f "$APK" ]; then
  mkdir -p epic-os/directors-desk/app && cp "$APK" epic-os/directors-desk/app/crew-radio.apk && echo "Crew Radio app included"
else
  echo "note: no Crew Radio app in this build"
fi
cp -a "$ROOT/system/." epic-os/
echo "$VERSION" > epic-os/VERSION
echo "::endgroup::"

echo "::group::5 · Boot menu"
xorriso -osirrox on -indev "$ISO" -extract /boot/grub/grub.cfg grub.cfg -extract /md5sum.txt md5sum.txt
chmod u+w grub.cfg md5sum.txt
sed -i -e 's/^set timeout=.*/set timeout=10/' \
       -e "s/menuentry \"Try or Install Ubuntu Server\"/menuentry \"Install Epic OS (erases this computer's disk)\"/" grub.cfg
grep -q "Epic OS" grub.cfg || echo "note: menu title unchanged (Ubuntu renamed it)"
NEWSUM=$(md5sum grub.cfg | cut -d' ' -f1)
sed -i "s#^[0-9a-f]\{32\}  \./boot/grub/grub\.cfg\$#$NEWSUM  ./boot/grub/grub.cfg#" md5sum.txt
echo "::endgroup::"

echo "::group::6 · Build the ISO"
OUTISO="$OUT/epic-os-$VERSION-amd64.iso"
xorriso -indev "$ISO" -outdev "$OUTISO" \
  -map "$ROOT/autoinstall.yaml" /autoinstall.yaml \
  -map epic-os /epic-os \
  -map grub.cfg /boot/grub/grub.cfg \
  -map md5sum.txt /md5sum.txt \
  -boot_image any replay
(cd "$OUT" && sha256sum ./*.iso > SHA256SUMS)
printf 'Base: %s\nNode: %s\nDesk commit: %s\n' "$ISO" "$NODE" "$(cat epic-os/DESK_COMMIT)" > "$OUT/BUILD.txt"
ls -lh "$OUT"
echo "::endgroup::"
