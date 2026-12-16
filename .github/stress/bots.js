const mineflayer = require('mineflayer');

const HOST = process.env.MC_HOST || '127.0.0.1';
const PORT = Number(process.env.MC_PORT || 25565);
const COUNT = Number(process.env.BOT_COUNT || 12);
const DURATION_MS = Number(process.env.DURATION_MINUTES || 8) * 60_000;
const PREFIX = 'SCLoad';
const bots = [];
const failures = [];
let stopping = false;
let spawned = 0;

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

function recordFailure(name, error) {
  const message = String(error?.message || error);
  failures.push({ name, message, at: new Date().toISOString() });
  console.error(`[BOT-ERROR] ${name}: ${message}`);
}

async function runBot(index) {
  const username = `${PREFIX}${String(index).padStart(2, '0')}`;
  const bot = mineflayer.createBot({
    host: HOST,
    port: PORT,
    username,
    auth: 'offline',
    version: false,
    hideErrors: false,
  });
  bots.push(bot);

  bot.on('error', error => recordFailure(username, error));
  bot.on('kicked', reason => recordFailure(username, `kicked: ${JSON.stringify(reason)}`));
  bot.on('end', reason => {
    if (!stopping) recordFailure(username, `unexpected disconnect: ${reason || 'unknown'}`);
  });

  await new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('login timeout')), 90_000);
    bot.once('spawn', () => {
      clearTimeout(timeout);
      spawned++;
      console.log(`[BOT-SPAWN] ${username}`);
      resolve();
    });
    bot.once('error', error => {
      clearTimeout(timeout);
      reject(error);
    });
  });

  let iteration = 0;
  const started = Date.now();
  while (!stopping && Date.now() - started < DURATION_MS) {
    if (!bot.entity) break;
    try {
      const phase = iteration % 4;
      bot.clearControlStates();
      if (phase === 0) {
        bot.setControlState('forward', true);
        bot.setControlState('sprint', true);
      } else if (phase === 1) {
        bot.setControlState('back', true);
        bot.setControlState('jump', true);
      } else if (phase === 2) {
        bot.setControlState('left', true);
      } else {
        bot.setControlState('right', true);
      }
      if (iteration % 3 === 0) bot.look((iteration % 12) * Math.PI / 6, 0, true);
      if (iteration % 5 === 0) bot.chat('/sourcecore info');
      if (iteration % 7 === 0) bot.chat('/sourcecore modules list');
      if (iteration % 11 === 0) bot.chat('SourceCore automated load probe');
      if (iteration % 13 === 0) bot.chat('/ping');
      iteration++;
    } catch (error) {
      recordFailure(username, error);
    }
    await sleep(2_000 + (index % 4) * 250);
  }
  bot.clearControlStates();
}

async function main() {
  if (!Number.isInteger(COUNT) || COUNT < 4 || COUNT > 24) throw new Error('BOT_COUNT must be between 4 and 24');
  if (!Number.isInteger(Number(process.env.DURATION_MINUTES || 8)) ||
      Number(process.env.DURATION_MINUTES || 8) < 2 ||
      Number(process.env.DURATION_MINUTES || 8) > 20) throw new Error('DURATION_MINUTES must be between 2 and 20');

  console.log(`[LOAD-START] bots=${COUNT} durationMinutes=${DURATION_MS / 60_000}`);
  const results = [];
  for (let i = 1; i <= COUNT; i++) {
    results.push(runBot(i).catch(error => recordFailure(`${PREFIX}${String(i).padStart(2, '0')}`, error)));
    await sleep(1_000);
  }
  await Promise.all(results);
  stopping = true;
  await Promise.all(bots.map(bot => new Promise(resolve => {
    if (!bot || !bot._client || bot._client.ended) return resolve();
    bot.quit('SourceCore load test complete');
    setTimeout(resolve, 2_000);
  })));
  console.log(`[LOAD-RESULT] spawnedBots=${spawned}/${COUNT} failures=${failures.length}`);
  require('node:fs').writeFileSync('load-results.json', JSON.stringify({
    requestedBots: COUNT,
    spawnedBots: spawned,
    durationMinutes: DURATION_MS / 60_000,
    failures,
    completedAt: new Date().toISOString(),
  }, null, 2));
  if (failures.length || spawned !== COUNT) process.exitCode = 1;
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
