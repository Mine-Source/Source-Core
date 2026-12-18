import mineflayer from 'mineflayer';
import fs from 'node:fs';
import { execFileSync } from 'node:child_process';

const HOST = process.env.MC_HOST ?? '127.0.0.1';
const PORT = Number(process.env.MC_PORT ?? 25565);
const TOTAL = Number(process.env.BOT_COUNT ?? 25);
const HOLD_MS = Number(process.env.HOLD_MS ?? 300_000);
const BATCH_SIZE = 5;
const BATCH_DELAY_MS = 12_000;
const bots = [];
const failures = [];
const consoleFd = fs.openSync('staging/server.stdin', 'w');
const serverPid = fs.readFileSync('staging/server.pid', 'utf8').trim();
let metricSamples = 0;
function collectMetrics() {
  try {
    const sample = execFileSync('ps', ['-p', serverPid, '-o', 'etime=,%cpu=,%mem=,rss=,vsz=,stat='], {encoding:'utf8'}).trim();
    console.log(JSON.stringify({event:'server-resource-sample', sample}));
    fs.appendFileSync('staging/process-metrics.txt', new Date().toISOString() + ' ' + sample + '\n');
    fs.writeSync(consoleFd, 'tps\nmspt\n');
    metricSamples++;
  } catch (error) {
    failures.push(`resource sample: ${error.message}`);
  }
}
let stopping = false;

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

function connect(index, attempt = 0) {
  return new Promise((resolve, reject) => {
    const username = `LoadBot${String(index).padStart(2, '0')}`;
    const bot = mineflayer.createBot({
      host: HOST,
      port: PORT,
      username,
      auth: 'offline',
      version: false,
      hideErrors: false,
    });
    let spawned = false;
    const timeout = setTimeout(() => {
      if (!spawned) {
        bot.quit('spawn timeout');
        reject(new Error(`${username} failed to spawn within 45s`));
      }
    }, 45_000);
    bot.once('spawn', () => {
      spawned = true;
      clearTimeout(timeout);
      bots[index] = bot;
      console.log(JSON.stringify({event:'spawn', username, online:bots.filter(Boolean).length}));
      resolve(bot);
    });
    bot.on('kicked', reason => {
      const message = typeof reason === 'string' ? reason : JSON.stringify(reason);
      if (!stopping) failures.push(`${username} kicked: ${message}`);
    });
    bot.on('error', error => {
      if (!stopping) failures.push(`${username}: ${error.message}`);
    });
    bot.on('end', () => {
      clearTimeout(timeout);
      if (!stopping && spawned) console.log(JSON.stringify({event:'disconnect', username}));
    });
  });
}

try {
  console.log(JSON.stringify({event:'load-start', total:TOTAL, holdMs:HOLD_MS}));
  for (let start = 0; start < TOTAL; start += BATCH_SIZE) {
    const end = Math.min(start + BATCH_SIZE, TOTAL);
    const results = await Promise.allSettled(
      Array.from({length:end-start}, (_, offset) => connect(start + offset))
    );
    for (const result of results) {
      if (result.status === 'rejected') failures.push(result.reason.message);
    }
    await sleep(BATCH_DELAY_MS);
  }

  const active = bots.filter(Boolean);
  if (active.length < Math.ceil(TOTAL * 0.9)) {
    throw new Error(`Only ${active.length}/${TOTAL} simulated clients spawned`);
  }

  fs.writeSync(consoleFd, 'op LoadBot00\n');
  await sleep(2_000);
  const admin = active[0];
  const commandMessages = [];
  admin.on('message', message => commandMessages.push(message.toString()));
  for (const command of ['/help', '/list']) {
    const before = commandMessages.length;
    admin.chat(command);
    await sleep(2_000);
    if (commandMessages.length === before) {
      failures.push(`Player command produced no response: ${command}`);
    }
  }
  for (const command of ['/sourcecore info', '/sourcecore modules list', '/sourcecore diagnose text', '/sourcecore reload']) {
    admin.chat(command);
    await sleep(1_500);
  }

  // Real Paper integration probe for the opt-in MobStacking module.
  // The workflow enables the module in its isolated data directory only.
  admin.chat('/gamerule doMobLoot false');
  await sleep(300);
  admin.chat('/gamerule doMobSpawning false');
  await sleep(300);
  admin.chat('/difficulty normal');
  await sleep(300);
  admin.chat('/summon minecraft:cow ~ ~ ~ {NoAI:1b,PersistenceRequired:0b}');
  await sleep(500);
  // Keep the fixture identical: Bukkit rejects persistent mobs from stacking.
  admin.chat('/summon minecraft:cow ~ ~ ~ {NoAI:1b,PersistenceRequired:0b}');
  await sleep(1_500);
  admin.chat('/sourcecore stacker scan');
  await sleep(6_000);
  const stackStatsStart = commandMessages.length;
  admin.chat('/sourcecore stacker stats');
  await sleep(1_500);
  const stackStats = commandMessages.slice(stackStatsStart).join(' ').replace(/§[0-9a-fk-or]/gi, '');
  const stackMatch = stackStats.match(/(?:Merges|Fusiones):\s*(\d+).*?(?:absorbed creatures|criaturas absorbidas):\s*(\d+)/i);
  if (!stackMatch || Number(stackMatch[1]) < 1 || Number(stackMatch[2]) < 1) {
    failures.push('MobStacking failed to merge two nearby summoned cows; stats=' + stackStats.slice(-1200));
  } else {
    console.log(JSON.stringify({event:'mob-stacking-pass', merges:Number(stackMatch[1]), absorbed:Number(stackMatch[2])}));
  }
  admin.chat('/kill @e[type=minecraft:cow,distance=..8]');
  await sleep(500);

  let guiWindows = 0;
  for (const command of ['/guide', '/preferences', '/craft', '/anvil']) {
    const opened = new Promise(resolve => {
      const timer = setTimeout(() => resolve(false), 4_000);
      admin.once('windowOpen', window => {
        clearTimeout(timer);
        guiWindows++;
        setTimeout(() => {
          try { admin.closeWindow(window); } catch {}
        }, 500);
        resolve(true);
      });
    });
    admin.chat(command);
    if (!await opened) failures.push(`GUI command did not open a window: ${command}`);
    await sleep(1_000);
  }
  console.log(JSON.stringify({event:'functional-probes', admin:admin.username, guiWindows}));
  const started = Date.now();
  let cycle = 0;
  while (Date.now() - started < HOLD_MS) {
    cycle++;
    for (let i = 0; i < active.length; i++) {
      const bot = active[i];
      if (!bot.entity || !bot.player) continue;
      try {
        bot.setControlState('forward', cycle % 2 === 0);
        bot.setControlState('jump', cycle % 5 === 0);
        if (cycle % 3 === 0) bot.chat('SourceCore automated load probe');
        if (cycle % 4 === 0) bot.chat('/list');
        if (cycle % 7 === 0) bot.chat('/sourcecore info');
        if (cycle % 11 === 0) bot.look((cycle * 0.17 + i) % (Math.PI * 2), 0, true);
      } catch (error) {
        failures.push(`action ${bot.username}: ${error.message}`);
      }
    }
    if (cycle % 15 === 0) collectMetrics();
    if (cycle % 10 === 0) {
      console.log(JSON.stringify({event:'heartbeat', cycle, active:active.filter(b => b.entity).length, failures:failures.length}));
    }
    await sleep(2_000);
  }

  if (failures.length) {
    console.error(JSON.stringify({event:'client-errors', failures:failures.slice(0, 30)}));
    throw new Error(`${failures.length} client-side errors during simulated load`);
  }
  console.log(JSON.stringify({event:'load-pass', clients:active.length, durationMs:Date.now()-started, cycles:cycle, metricSamples, guiWindows}));
} finally {
  stopping = true;
  for (const bot of bots.filter(Boolean)) {
    try { bot.quit('load test complete'); } catch {}
  }
  await sleep(2_000);
  try { fs.writeSync(consoleFd, 'tps\nmspt\nsourcecore diagnose text\n'); fs.closeSync(consoleFd); } catch {}
}
