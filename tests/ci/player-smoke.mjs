import mineflayer from 'mineflayer';

const HOST = process.env.MC_HOST ?? '127.0.0.1';
const PORT = Number(process.env.MC_PORT ?? 25565);
const VERSION = process.env.MC_VERSION ?? '1.21.11';

const bots = [];
const logs = new Map();

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

function createTestBot(username) {
  const bot = mineflayer.createBot({
    host: HOST,
    port: PORT,
    username,
    version: VERSION,
    auth: 'offline',
    hideErrors: false,
  });
  const messages = [];
  logs.set(username, messages);
  bot.__sourceCoreExpectedDisconnect = false;
  bot.__sourceCoreUnexpectedError = null;
  bot.on('error', error => {
    if (bot.__sourceCoreExpectedDisconnect && ['EPIPE', 'ECONNRESET'].includes(error?.code)) {
      return;
    }
    bot.__sourceCoreUnexpectedError = error;
    console.error(`Unexpected Mineflayer error for ${username}:`, error);
  });
  bot._client?.on('error', error => {
    if (bot.__sourceCoreExpectedDisconnect && ['EPIPE', 'ECONNRESET'].includes(error?.code)) {
      return;
    }
    bot.__sourceCoreUnexpectedError = error;
    console.error(`Unexpected Minecraft protocol error for ${username}:`, error);
  });
  bot.on('messagestr', (message, position) => {
    messages.push({ message: String(message), position: String(position ?? '') });
  });
  bots.push(bot);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`${username} did not spawn in 30 seconds`)), 30_000);
    bot.once('spawn', () => {
      clearTimeout(timer);
      resolve(bot);
    });
    bot.once('error', error => {
      clearTimeout(timer);
      reject(error);
    });
  });
}

async function waitFor(username, predicate, description, timeout = 10_000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const found = (logs.get(username) ?? []).find(entry => predicate(entry.message));
    if (found) return found.message;
    await sleep(100);
  }
  const recent = (logs.get(username) ?? []).slice(-20).map(entry => entry.message);
  throw new Error(`Timeout waiting for ${description} on ${username}. Recent messages: ${JSON.stringify(recent)}`);
}

function containsAny(text, alternatives) {
  return alternatives.some(value => text.toLowerCase().includes(value.toLowerCase()));
}

async function main() {
  let [first, second] = await Promise.all([
    createTestBot('SourceCoreBotA'),
    createTestBot('SourceCoreBotB'),
  ]);
  await sleep(1_500);

  // /afk: the affected player receives a private confirmation, while other players
  // receive the public announcement. The affected player must not receive both.
  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/afk');

  const selfAfk = await waitFor(first.username,
    message => containsAny(message, ['You are now AFK', 'Ahora estás AFK']),
    'private AFK confirmation');
  const publicAfk = await waitFor(second.username,
    message => message.includes(first.username) && containsAny(message, ['now AFK', 'está ahora AFK']),
    'public AFK announcement');

  if (containsAny(selfAfk, ['now AFK', 'está ahora AFK']) && selfAfk.includes(first.username)) {
    throw new Error('The affected player received the public AFK announcement instead of a private confirmation.');
  }
  console.log('PASS: AFK enter routes private confirmation and public announcement separately.');
  console.log(`  private: ${selfAfk}`);
  console.log(`  public:  ${publicAfk}`);

  // /afk again: verify the same routing for leaving AFK.
  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/afk');

  const selfExit = await waitFor(first.username,
    message => containsAny(message, ['You are no longer AFK', 'Ya no estás AFK']),
    'private AFK exit confirmation');
  const publicExit = await waitFor(second.username,
    message => message.includes(first.username) && containsAny(message, ['no longer AFK', 'ya no está AFK']),
    'public AFK exit announcement');
  console.log('PASS: AFK exit routes private confirmation and public announcement separately.');
  console.log(`  private: ${selfExit}`);
  console.log(`  public:  ${publicExit}`);

  // /list is informational and must be returned only to the command sender.
  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/sourcecore:list');
  await waitFor(first.username,
    message => message.toLowerCase().includes('players') || message.toLowerCase().includes('jugadores')
      || message.includes('SourceCoreBotA'),
    'private /list response');
  await sleep(1_000);
  if ((logs.get(second.username) ?? []).length > 0) {
    throw new Error(`/list leaked a private response to the other player: ${JSON.stringify(logs.get(second.username))}`);
  }
  console.log('PASS: /list response stays private to the command sender.');

  // Additional informational commands must also answer only their sender.
  async function assertPrivateCommand(command, description) {
    logs.get(first.username).length = 0;
    logs.get(second.username).length = 0;
    first.chat(command);
    await waitFor(first.username, message => message.trim().length > 0, description);
    await sleep(500);
    if ((logs.get(second.username) ?? []).length > 0) {
      throw new Error(`${command} leaked a private response to the other player: ${JSON.stringify(logs.get(second.username))}`);
    }
    console.log(`PASS: ${command} responds privately to its sender.`);
  }

  await assertPrivateCommand('/near', 'nearby players response');
  await assertPrivateCommand('/compass', 'compass response');
  await assertPrivateCommand('/depth', 'depth response');
  await assertPrivateCommand('/ping', 'ping response');

  // A regular player may use public commands but must not execute admin actions.
  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/sourcecore reload');
  await waitFor(first.username,
    message => containsAny(message, ['permission', 'permiso']),
    'permission denial for non-operator admin command');
  await sleep(500);
  if ((logs.get(second.username) ?? []).length > 0) {
    throw new Error('The admin permission denial was unexpectedly broadcast to another player.');
  }
  console.log('PASS: a non-operator cannot execute /sourcecore reload; denial stays private.');

  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/sourcecore:heal SourceCoreBotB');
  await waitFor(first.username,
    message => containsAny(message, ['permission', 'permiso']),
    'permission denial for healing another player');
  await sleep(500);
  if ((logs.get(second.username) ?? []).length > 0) {
    throw new Error('A player without sourcecore.heal.others caused a target-facing response.');
  }
  console.log('PASS: a non-operator cannot target another player with /heal; denial stays private.');

  // GUI smoke checks: open real server inventories through player commands and
  // verify the expected menu size before closing them cleanly.
  async function openMenu(command, minimumSlots, description) {
    const opened = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`Timed out opening ${description} with ${command}`)), 10_000);
      first.once('windowOpen', window => {
        clearTimeout(timer);
        resolve(window);
      });
    });
    first.chat(command);
    const window = await opened;
    if (!window || !Array.isArray(window.slots) || window.slots.length < minimumSlots) {
      throw new Error(`${description} opened with an unexpected inventory size.`);
    }
    first.closeWindow(window);
    await sleep(300);
    console.log(`PASS: ${description} opens a ${window.slots.length}-slot GUI.`);
  }

  await openMenu('/preferences', 27, 'player preferences menu');
  await openMenu('/guide', 36, 'interactive guide menu');

  // Exercise a real preference click: disabling notifications must suppress
  // AFK broadcasts to that viewer without suppressing the affected player's reply.
  const notificationsMenu = new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Timed out opening the second player preferences menu')), 10_000);
    second.once('windowOpen', window => {
      clearTimeout(timer);
      resolve(window);
    });
  });
  second.chat('/preferences');
  const secondMenu = await notificationsMenu;
  await second.clickWindow(11, 0, 0);
  await sleep(500);
  second.closeWindow(secondMenu);

  // Reconnect the viewer to prove the preference survives a real session boundary
  // and is restored from SQLite rather than only held in memory.
  const previousSecond = second;
  const disconnected = new Promise(resolve => {
    if (previousSecond.ended) return resolve();
    previousSecond.once('end', resolve);
    setTimeout(resolve, 2_000);
  });
  previousSecond.__sourceCoreExpectedDisconnect = true;
  previousSecond.quit('Reconnect to verify persisted SourceCore preference');
  await disconnected;
  if (previousSecond.__sourceCoreUnexpectedError) {
    throw previousSecond.__sourceCoreUnexpectedError;
  }
  second = await createTestBot('SourceCoreBotB');
  await sleep(1_000);
  if (second.__sourceCoreUnexpectedError) {
    throw second.__sourceCoreUnexpectedError;
  }
  console.log('PASS: player notification preference survives disconnect/reconnect.');

  logs.get(first.username).length = 0;
  logs.get(second.username).length = 0;
  first.chat('/afk');
  await waitFor(first.username,
    message => containsAny(message, ['You are now AFK', 'Ahora estás AFK']),
    'private AFK confirmation with viewer notifications disabled');
  await sleep(1_000);
  if ((logs.get(second.username) ?? []).some(entry => entry.message.includes(first.username)
      && containsAny(entry.message, ['now AFK', 'está ahora AFK']))) {
    throw new Error('AFK broadcast was not suppressed for a viewer with notifications disabled.');
  }
  first.chat('/afk');
  await waitFor(first.username,
    message => containsAny(message, ['You are no longer AFK', 'Ya no estás AFK']),
    'private AFK exit confirmation with viewer notifications disabled');
  await sleep(1_000);
  if ((logs.get(second.username) ?? []).some(entry => entry.message.includes(first.username)
      && containsAny(entry.message, ['no longer AFK', 'ya no está AFK']))) {
    throw new Error('AFK exit broadcast was not suppressed for a viewer with notifications disabled.');
  }
  console.log('PASS: disabling notifications in the preferences GUI suppresses AFK broadcasts for that viewer.');

  // Restore the default so this test does not leave a changed preference behind.
  const restoreMenu = new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Timed out reopening preferences to restore notifications')), 10_000);
    second.once('windowOpen', window => {
      clearTimeout(timer);
      resolve(window);
    });
  });
  second.chat('/preferences');
  const restoreWindow = await restoreMenu;
  await second.clickWindow(11, 0, 0);
  await sleep(500);
  second.closeWindow(restoreWindow);

  console.log('PASS: two simulated Minecraft clients completed player-facing integration checks.');
}

try {
  await main();
} catch (error) {
  console.error(error);
  process.exitCode = 1;
} finally {
  await Promise.all(bots.map(bot => new Promise(resolve => {
    if (!bot || bot.ended) return resolve();
    bot.once('end', resolve);
    bot.quit('SourceCore CI test complete');
    setTimeout(resolve, 2_000);
  })));
}
