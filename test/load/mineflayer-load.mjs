import mineflayer from 'mineflayer';

const HOST = process.env.MC_HOST ?? '127.0.0.1';
const PORT = Number(process.env.MC_PORT ?? 25565);
const TOTAL = Number(process.env.BOT_COUNT ?? 25);
const HOLD_MS = Number(process.env.HOLD_MS ?? 300_000);
const BATCH_SIZE = 5;
const BATCH_DELAY_MS = 12_000;
const bots = [];
const failures = [];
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
    if (cycle % 10 === 0) {
      console.log(JSON.stringify({event:'heartbeat', cycle, active:active.filter(b => b.entity).length, failures:failures.length}));
    }
    await sleep(2_000);
  }

  if (failures.length) {
    console.error(JSON.stringify({event:'client-errors', failures:failures.slice(0, 30)}));
    throw new Error(`${failures.length} client-side errors during simulated load`);
  }
  console.log(JSON.stringify({event:'load-pass', clients:active.length, durationMs:Date.now()-started, cycles:cycle}));
} finally {
  stopping = true;
  for (const bot of bots.filter(Boolean)) {
    try { bot.quit('load test complete'); } catch {}
  }
  await sleep(2_000);
}
