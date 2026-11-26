/* Epic OS · STATUS SCREEN (tty1 on the NUC's HDMI)
   What the box is doing, at a glance, plus the Director's join-sheet QR code.
   Read-only: it shows, it never changes anything.
   Concept & design: Ovi Demetrian · built with Claude */
'use strict';
const fs = require('fs'), path = require('path'), net = require('net');
const { execFileSync } = require('child_process');

const BOX = process.env.SHOWBOX || '/home/show/showbox';
const NICS_FILE = process.env.EPIC_NICS || '/etc/epic-os/nics.json';
const W = 80;
let qrcode = null;
try { qrcode = require(path.join(BOX, 'vendor', 'qrcode.js')); } catch {}

const C = { r: '\x1b[0m', b: '\x1b[1m', red: '\x1b[31m', yel: '\x1b[33m', blu: '\x1b[34;1m', grn: '\x1b[32m', dim: '\x1b[2m' };
const ok = (v, yes, no) => v ? `${C.grn}●${C.r} ${yes}` : `${C.red}○${C.r} ${no}`;
const json = f => { try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch { return null; } };
const carrier = i => { try { return fs.readFileSync(`/sys/class/net/${i}/carrier`, 'utf8').trim() === '1'; } catch { return false; } };
const unit = u => { try { return execFileSync('systemctl', ['is-active', u], { stdio: ['ignore', 'pipe', 'ignore'] }).toString().trim(); }
                    catch (e) { return (e.stdout || '').toString().trim() || 'inactive'; } };
const visible = s => s.replace(/\x1b\[[0-9;]*m/g, '').length;
const pad = (s, n) => s + ' '.repeat(Math.max(0, n - visible(s)));
const cut = (s, n) => s.length > n ? s.slice(0, n - 1) + '…' : s;

function reach(host, port, ms = 700) {
  return new Promise(res => {
    if (!host) return res(false);
    const s = net.connect({ host, port, timeout: ms });
    const done = v => { s.destroy(); res(v); };
    s.on('connect', () => done(true)); s.on('timeout', () => done(false)); s.on('error', () => done(false));
  });
}

/* QR with half blocks: two modules per text row, light modules drawn in white on the black console. */
function qrLines(text) {
  if (!qrcode || !text) return [];
  const q = qrcode(0, 'L'); q.addData(text); q.make();
  const n = q.getModuleCount(), m = 2;
  const dark = (r, c) => r >= 0 && c >= 0 && r < n && c < n && q.isDark(r, c);
  const out = [];
  for (let r = -m; r < n + m; r += 2) {
    let s = '';
    for (let c = -m; c < n + m; c++) {
      const t = dark(r, c), b = dark(r + 1, c);
      s += t && b ? ' ' : t ? '▄' : b ? '▀' : '█';
    }
    out.push(s);
  }
  return out;
}

async function frame() {
  const cfg = json(path.join(BOX, 'show.json')) || {};
  const nics = json(NICS_FILE) || {};
  const tokens = json(path.join(BOX, 'state', 'tokens.json')) || {};
  const host = cfg.address || '192.168.50.10', port = cfg.https || 8443, http = cfg.http || 8080;
  const dir = Object.entries(tokens).find(([, p]) => p.role === 'Director' && p.device === 'desk')
           || Object.entries(tokens).find(([, p]) => p.role === 'Director');
  const sheet = dir ? `https://${host}:${port}/box/qr?t=${dir[0]}` : '';
  const core = (cfg.cores || [])[0];

  const boxUp = unit('showbox') === 'active';
  const showCable = nics.show && carrier(nics.show);
  const coreCable = nics.core && carrier(nics.core);
  const coreUp = await reach(core && core.host, (core && core.port) || 1710);
  const fw = unit('nftables') === 'active';
  const clock = unit('chrony') === 'active';
  const ready = boxUp && showCable && coreUp && fw;

  const R = [
    `${C.yel}${C.b}Ep¡cOS${C.r}  ${C.dim}show box${C.r}`,
    `${C.blu}MADE BY OVI${C.r}`,
    '',
    cut(`Show  ${cfg.title || cfg.show || '—'}`, 40),
    `Box   ${ok(boxUp, 'running', 'stopped')}`,
    `Show  ${ok(showCable, `${nics.show || '?'} · cable`, nics.show ? `${nics.show} · no cable` : 'no port')}`,
    `Core  ${ok(coreCable, `${nics.core} · cable`, nics.core ? `${nics.core} · no cable` : 'no 2nd port')}`,
    `Q-SYS ${ok(coreUp, `${core ? core.host : '?'} answers`, `${core ? core.host : 'none set'} silent`)}`,
    `Wall  ${ok(fw, 'firewall on', 'firewall OFF')}`,
    `Clock ${ok(clock, 'show clock', 'no show clock')}`,
    '',
    sheet ? 'Director: scan to open the join sheet' : `${C.yel}Waiting for the show box…${C.r}`,
    cut(`Trust step: http://${host}:${http}/`, 40),
    '',
    ready ? `${C.grn}${C.b}Ready. Break a leg.${C.r}` : `${C.red}${C.b}Not ready yet.${C.r}`,
    '',
    `${C.dim}${new Date().toLocaleTimeString('en-GB')} · Alt+F2 login${C.r}`,
    `${C.dim}sudo epic-core-password${C.r}`,
    `${C.dim}sudo epic-os-network${C.r}`,
  ];
  const L = qrLines(sheet);
  const left = Math.max(38, L.length ? visible(L[0]) + 1 : 0);
  const rows = Math.max(L.length, R.length);
  const lines = [];
  for (let i = 0; i < rows; i++) lines.push(cut(pad(L[i] || '', left), W) + ' ' + (R[i] || ''));
  return lines.join('\n');
}

async function draw() {
  try { process.stdout.write('\x1b[?25l\x1b[H\x1b[2J' + await frame() + '\n'); }
  catch (e) { process.stdout.write('\x1b[H\x1b[2Jstatus screen error: ' + e.message + '\n'); }
}
if (process.argv.includes('--once')) frame().then(s => console.log(s));
else { draw(); setInterval(draw, 5000); }
