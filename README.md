# Ep¡cOS

**Epic OS** — the operating system of the EPIC family. First edition: the show box for the Director's Desk. Ubuntu 24.04 LTS, set up as a single-purpose appliance for an Intel NUC (or any small x86-64 PC). Power on, and the box runs the show network: the Desk on the director's tablet, Crew Radio on the phones, the bridge to the Q-SYS Core, and the show log. It needs no internet and no cloud at showtime.

Concept & design: **Ovi Demetrian**

---

## What happens when the box powers on

1. **Two networks, kept apart.** The first wired port is the show LAN (`192.168.50.10`, to the travel router). The second is the Core LAN (`192.168.60.10`, one cable to the Q-SYS Core). Nothing is routed between them.
2. **Firewall on.** Only the Desk (8443) and the certificate step (8080) are open, and only on the show LAN. SSH is not installed.
3. **Show clock.** The box keeps the time for the whole show, without internet.
4. **Show box running.** It starts by itself and restarts itself if it ever stops.
5. **Status screen** on the NUC's HDMI. Each line shows a green dot when it works and a red one when it doesn't (box, cables, Q-SYS, firewall, clock), next to the **Director's QR code**. When everything is green, the screen says *Ready. Break a leg.*

The Desk and the show box are taken from [directors-desk](https://github.com/ovidemetrian/directors-desk) at build time. Everything in its [show box guide](https://github.com/ovidemetrian/directors-desk/tree/main/showbox) applies; this OS does the "first time on the NUC" part for you.

## Install

1. **Download** the newest build: **Releases** → newest → the *build* link → **Artifacts** (a zip of about 3 GB; unzip it to get the `.iso`).
2. **Flash** the `.iso` to a USB stick (8 GB or more) with [balenaEtcher](https://etcher.balena.io) or [Rufus](https://rufus.ie).
3. **Boot the NUC from the stick.** On Intel NUCs, press F10 at power-on for the boot menu. Choose **Install Epic OS**.
4. When asked **"Continue with autoinstall?"**, type `yes`. ⚠️ **This erases the NUC's disk.**
5. It installs and restarts by itself (about 10–15 minutes). Remove the stick when it restarts.
6. The status screen appears. Install with an internet cable plugged in if you can: it fetches the newest security updates. The show box itself never needs internet.

## After installing

| Task | How |
|---|---|
| Log in (maintenance) | `Alt+F2` · user `director`, password `breakaleg` · you must choose a new password at the first login |
| Q-SYS Core password | `sudo epic-core-password` (stored only on the box, readable by the show box alone) |
| Added a USB Ethernet adapter for the Core | `sudo epic-os-network` |
| Back to the status screen | `Alt+F1` |
| Per show (call sheet, SSID, Core address) | `show.json` in the show box, as in the show box guide |

## Honest limits

- **Not yet tested on real hardware.** The first install on a NUC is the real test (network chips, display).
- **Installing without internet:** the show box, Node.js and the firewall packages are on the stick. If a package can't be installed offline, the status screen shows that line in red.
- **The ISO is about 3 GB**, which is larger than GitHub's 2 GB limit for release files. That's why it's downloaded from the build's *Artifacts*, which are kept 30 days. Run the build again anytime: **Actions → Build Epic OS → Run workflow**.

## How it's built

`build/build-iso.sh` runs on GitHub Actions. It takes the official Ubuntu Server 24.04 LTS ISO (Ubuntu's signature and checksum verified), adds `autoinstall.yaml` and the `/epic-os` payload, and keeps Ubuntu's own boot loaders (BIOS and UEFI); only the menu title changes.

| Path | Job |
|---|---|
| `autoinstall.yaml` | The installer's answers: disk, user, no SSH, reboot |
| `system/install-in-target.sh` | Installs Node.js, firewall, clock, the show box and the services |
| `system/bin/epic-os-firstboot` | First boot on the real hardware: network, firewall, certificates, show box |
| `system/bin/epic-os-network` | Detects the wired ports, sets both LANs, fits the firewall to the real port names |
| `system/bin/screen.js` | Status screen with the Director's QR code |
| `system/bin/epic-core-password` | Sets the Q-SYS password on the box |

---

<sub>Built with Claude.</sub>
