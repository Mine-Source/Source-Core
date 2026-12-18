import fs from "node:fs";
import path from "node:path";
import { spawn, execFileSync } from "node:child_process";
import { setTimeout as delay } from "node:timers/promises";
import fg from "fast-glob";
import { parse as parseYaml } from "yaml";
import mineflayer from "mineflayer";
import { Rcon } from "rcon-client";

const workspace = process.env.GITHUB_WORKSPACE || process.cwd();
const manifestPath = process.argv[2];
const report = {
  schemaVersion: 1, plugin: null, startedAt: new Date().toISOString(),
  checks: [], metrics: [], interactions: [], warnings: [],
  summary: { passed: 0, failed: 0, commands: 0, aliases: 0, menuRoots: 0, menuNavigationClicks: 0, menuButtons: 0, menuStates: 0, players: 0 }
};
let serverProcess = null;
let rcon = null;
let bots = [];
let logPath = null;

function check(name, condition, details = "") {
  report.checks.push({ name, passed: Boolean(condition), details: String(details || "") });
  if (condition) report.summary.passed++;
  else report.summary.failed++;
  return Boolean(condition);
}
function warn(name, details = "") {
  report.warnings.push({ name, details: String(details || "") });
}
function sleep(ms) { return delay(ms); }
function readLog() { try { return fs.readFileSync(logPath, "utf8"); } catch { return ""; } }
function norm(value) { return String(value ?? "").trim().toLowerCase(); }
function plainText(value) {
  return String(value ?? "")
    .replace(/§x(?:§[0-9a-f]){6}/gi, "")
    .replace(/§[0-9a-fk-or]/gi, "")
    .replace(/&x(?:&[0-9a-f]){6}/gi, "")
    .replace(/&[0-9a-fk-or]/gi, "")
    .replace(/\s+/g, " ")
    .trim();
}
function permissionGrantedByDefault(permission, permissions, isOp = false, visited = new Set()) {
  if (visited.has(permission)) return false;
  visited.add(permission);
  const meta = permissions?.[permission];
  const value = norm(meta?.default);
  let granted = value === "true" || value === "not op" || (isOp && value === "op");
  for (const [parent, parentMeta] of Object.entries(permissions || {})) {
    const children = parentMeta?.children;
    if (!children || typeof children !== "object") continue;
    const child = children[permission];
    if (child === true || norm(child) === "true") {
      if (permissionGrantedByDefault(parent, permissions, isOp, new Set(visited))) granted = true;
    } else if (child === false || norm(child) === "false") {
      if (permissionGrantedByDefault(parent, permissions, isOp, new Set(visited))) granted = false;
    }
  }
  return granted;
}
function esc(value) { return String(value).replace(/[.*+?^$()|[\]\\]/g, "\\$&"); }

async function waitUntil(predicate, timeoutMs, message, intervalMs = 250) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (predicate()) return;
    await sleep(intervalMs);
  }
  throw new Error(message);
}

function startServer(serverDir, paperJar, pluginJar, pluginName) {
  fs.mkdirSync(path.join(serverDir, "plugins"), { recursive: true });
  fs.copyFileSync(paperJar, path.join(serverDir, "paper.jar"));
  fs.copyFileSync(pluginJar, path.join(serverDir, "plugins", path.basename(pluginJar)));
  fs.writeFileSync(path.join(serverDir, "eula.txt"), "eula=true\n");
  fs.writeFileSync(path.join(serverDir, "server.properties"), [
    "online-mode=false", "server-ip=127.0.0.1", "server-port=25565",
    "max-players=64", "view-distance=3", "simulation-distance=3",
    "spawn-protection=0", "difficulty=peaceful", "gamemode=creative",
    "level-type=minecraft:flat", "generate-structures=false",
    "enable-rcon=true", "rcon.port=25575", "rcon.ip=127.0.0.1",
    "rcon.password=source-qa-ephemeral-only", "broadcast-rcon-to-ops=false", ""
  ].join("\n"));
  logPath = path.join(serverDir, "server.log");
  fs.writeFileSync(logPath, "");
  const out = fs.openSync(logPath, "a");
  serverProcess = spawn("java", [
    "-Xms512M", "-Xmx2G", "-XX:+UseG1GC",
    "-XX:StartFlightRecording=filename=source-qa.jfr,settings=profile,dumponexit=true,maxsize=64m",
    "-jar", "paper.jar", "--nogui"
  ], { cwd: serverDir, stdio: ["ignore", out, out] });
  serverProcess.on("error", error => fs.appendFileSync(logPath, "\nQA_PROCESS_ERROR: " + (error.stack || error) + "\n"));
  return serverProcess;
}

async function waitForServer(pluginName) {
  await waitUntil(() => {
    const text = readLog();
    return text.includes("Done (") && new RegExp("Enabling " + esc(pluginName) + "\\b", "i").test(text);
  }, 240000, "Paper did not enable " + pluginName + ".\n" + readLog().slice(-12000));
  const text = readLog();
  check("server-startup-clean", !/Error occurred while enabling|Could not load.*plugin|NoClassDefFoundError|Exception in server tick loop/i.test(text), text.slice(-2500));
}

async function connectRcon() {
  const end = Date.now() + 30000;
  let lastError;
  while (Date.now() < end) {
    try {
      return await Rcon.connect({ host: "127.0.0.1", port: 25575, password: "source-qa-ephemeral-only" });
    } catch (error) {
      lastError = error;
      await sleep(500);
    }
  }
  throw new Error("RCON not ready: " + (lastError?.message || "timeout"));
}

function createBot(username) {
  return new Promise((resolve, reject) => {
    const bot = mineflayer.createBot({
      host: "127.0.0.1", port: 25565, username,
      auth: "offline", version: false, hideErrors: false
    });
    let spawned = false;
    const timeout = setTimeout(() => {
      if (!spawned) {
        try { bot.quit("QA spawn timeout"); } catch {}
        reject(new Error(username + " did not spawn within 45 seconds"));
      }
    }, 45000);
    bot.once("spawn", () => {
      spawned = true;
      clearTimeout(timeout);
      bot.qaMessages = [];
      bot.on("messagestr", message => bot.qaMessages.push(String(message)));
      resolve(bot);
    });
    bot.once("kicked", reason => {
      if (!spawned) {
        clearTimeout(timeout);
        reject(new Error(username + " kicked: " + String(reason)));
      }
    });
    bot.once("error", error => {
      if (!spawned) {
        clearTimeout(timeout);
        reject(error);
      }
    });
  });
}

async function disconnectBots() {
  for (const bot of bots) { try { bot.quit("Source QA complete"); } catch {} }
  bots = [];
  await sleep(500);
}

function deniedMessage(messages) {
  return messages.some(value => /permission|permiso|not allowed|no autorizado|denied|access denied|no tienes acceso|no puedes ejecutar|unknown command|unknown or incomplete command/i.test(plainText(value)));
}

async function invoke(bot, command, durationMs = 650) {
  const before = bot.qaMessages.length;
  let opened = null;
  const onWindow = window => { opened = window; };
  bot.once("windowOpen", onWindow);
  bot.chat(command);
  await sleep(durationMs);
  bot.removeListener("windowOpen", onWindow);
  return { messages: bot.qaMessages.slice(before), window: opened || bot.currentWindow || null };
}

function scanRuntimeLog() {
  const log = readLog();
  const name = esc(report.plugin.name);
  const patterns = [
    new RegExp("Error occurred while enabling " + name, "i"),
    new RegExp("Could not load .*" + name, "i"),
    new RegExp(name + ".*(ERROR|SEVERE|Exception|NoClassDefFoundError)", "i"),
    /Exception in server tick loop/i, /OutOfMemoryError/i
  ];
  const hit = patterns.find(pattern => pattern.test(log));
  if (hit) throw new Error("Fatal runtime log pattern " + hit + ": " + log.slice(-4000));
}

async function verifyRuntimeCommandInventory(bot, namespace, commands, additionalAliases = []) {
  let completions = [];
  try {
    completions = await bot.tabComplete("/" + namespace + ":", true, false, 5000);
  } catch (error) {
    check("runtime-command-discovery-request", false, error.message);
  }
  const observed = new Set();
  for (const entry of completions || []) {
    const raw = typeof entry === "string" ? entry : String(entry?.match ?? entry?.text ?? "");
    const token = raw.trim().split(/\s+/)[0].replace(/^\//, "");
    const prefix = namespace + ":";
    if (token.toLowerCase().startsWith(prefix.toLowerCase())) {
      const label = token.slice(prefix.length).toLowerCase();
      if (label) observed.add(label);
    }
  }

  const expected = new Set();
  for (const [name, metadata] of Object.entries(commands || {})) {
    expected.add(name.toLowerCase());
    const aliases = Array.isArray(metadata?.aliases) ? metadata.aliases : metadata?.aliases ? [metadata.aliases] : [];
    for (const alias of aliases) expected.add(String(alias).toLowerCase());
  }
  for (const alias of additionalAliases || []) expected.add(String(alias).toLowerCase());

  check("runtime-command-discovery-nonempty", observed.size > 0,
    "No namespaced command completions returned for /" + namespace + ":");
  for (const label of expected) {
    check("runtime-command-registered:" + label, observed.has(label),
      "Expected /" + namespace + ":" + label + " in the server command tree.");
  }
  for (const label of observed) {
    check("runtime-command-inventory-complete:" + label, expected.has(label),
      "Server exposes /" + namespace + ":" + label + " but the checked-in manifest does not inventory it.");
  }
  report.commandDiscovery = {
    namespace,
    expected: [...expected].sort(),
    observed: [...observed].sort()
  };
}

async function dispatchCommands(commands, descriptor, namespace) {
  const admin = bots.find(bot => bot.username === "SourceQAAdmin");
  const guest = bots.find(bot => bot.username === "SourceQAGuest");
  check("qa-actors-connected", Boolean(admin && guest), "operator and non-operator actors are required");
  for (const [name, metadata] of Object.entries(commands || {})) {
    const command = "/" + namespace + ":" + name;
    const adminResult = await invoke(admin, command, 450);
    if (adminResult.window) { try { admin.closeWindow(adminResult.window); } catch {} }
    check("command-admin:" + name, !adminResult.messages.some(message => /unknown command|unknown or incomplete command/i.test(message)), adminResult.messages.slice(-3).join(" | "));
    report.summary.commands++;

    const permission = metadata?.permission;
    if (permission) {
      const permissionMeta = descriptor.permissions?.[permission];
      const defaultValue = norm(permissionMeta?.default);
      const knownDefault = ["op", "false", "true", "not op"].includes(defaultValue);
      if (permissionMeta && knownDefault) {
        const shouldAllow = permissionGrantedByDefault(permission, descriptor.permissions, false);
        const guestResult = await invoke(guest, command, 450);
        if (guestResult.window) { try { guest.closeWindow(guestResult.window); } catch {} }
        const denied = deniedMessage(guestResult.messages);
        if (shouldAllow) check("permission-default-allows-guest:" + name, !denied, guestResult.messages.slice(-4).join(" | "));
        else check("permission-guest-denied:" + name, denied, guestResult.messages.slice(-4).join(" | ") || "expected denial for " + permission);
      }
    }

    const aliases = Array.isArray(metadata?.aliases) ? metadata.aliases : metadata?.aliases ? [metadata.aliases] : [];
    for (const alias of aliases) {
      const aliasResult = await invoke(admin, "/" + namespace + ":" + alias, 300);
      if (aliasResult.window) { try { admin.closeWindow(aliasResult.window); } catch {} }
      check("command-alias:" + name + ":" + alias, !aliasResult.messages.some(message => /unknown command|unknown or incomplete command/i.test(message)), aliasResult.messages.slice(-2).join(" | "));
      report.summary.aliases++;
    }
    scanRuntimeLog();
  }
}

const safeNavigation = /\\b(back|return|next|previous|page|menu|hub|panel|settings|setting|preferences|preference|preferencias|language|idioma|staff|admin|games|game|juegos|desaf[ií]os|challenge|challenges|shop|shops|tienda|bank|banco|market|markets|mercado|auction|auctions|subasta|subastas|bazaar|bazar|vault|company|companies|empresa|treasury|stock|stocks|analytics|wallet|currency|moneda|warp|warps|home|homes|portal|spawn|arena|arenas|event|events|lobby|lobbies|map|maps|cosmetic|cosmetics|catalog|catalogo|category|categories|prefix|prefixes|tag|tags|color|colors|particle|particles|trail|trails|effect|effects|moderation|reports|tickets|helpop|punishment|permissions|groups|ranks|players|module|modules|tools|herramientas|limits|redstone|cleanup|chat|channel|channels|mail|mailbox|correo|inbox|bandeja|volver|regresar|siguiente|anterior|ayuda|informaci[oó]n|configuraci[oó]n|protecci[oó]n|servidor|idiomas|diagn[oó]stico|optimizaci[oó]n|alertas|asistente de configuraci[oó]n|primeros pasos|estaciones|limpieza segura|rendimiento|m[eé]tricas|estad[ií]sticas|inicio|men[uú] principal)\\b/i;
const unsafeAction = /^\\s*(?:buy|purchase|sell|delete|remove|confirm|claim|withdraw|deposit|transfer|pay|accept|reject|approve|ban|mute|kick|warn|punish|start|stop|enable|disable|reload|give|take|reset|clear|set|add|create|edit|toggle|equip|unequip|collect|redeem|upgrade|craft|reward|join|leave|teleport|save|discard|comprar|vender|borrar|eliminar|confirmar|reclamar|retirar|depositar|transferir|pagar|aceptar|rechazar|aprobar|expulsar|silenciar|advertir|castigar|iniciar|detener|activar|desactivar|recargar|dar|quitar|reiniciar|limpiar|establecer|agregar|crear|editar|alternar|equipar|desequipar|recoger|canjear|mejorar|fabricar|recompensa|unirse|salir|teletransportar|guardar|descartar)\\b/i;

async function crawlSafeNavigation(bot, window) {
  if (!window) return 0;
  const candidates = [];
  for (let slot = 0; slot < (window.slots || []).length; slot++) {
    const item = window.slots[slot];
    if (!item) continue;
    const label = itemLabel(item) + " " + String(item.name || "");
    if (safeNavigation.test(label) && !unsafeAction.test(label)) candidates.push(slot);
  }
  let tested = 0;
  for (const slot of candidates.slice(0, 12)) {
    await bot.clickWindow(slot, 0, 0);
    await sleep(400);
    tested++;
    if (!bot.currentWindow) break;
  }
  return tested;
}

function componentText(value, seen = new Set()) {
  if (typeof value === "string" || typeof value === "number") return String(value);
  if (!value || typeof value !== "object" || seen.has(value)) return "";
  seen.add(value);
  if (Array.isArray(value)) return value.map(part => componentText(part, seen)).join("");
  // Mineflayer exposes item custom_name as an NBT tree, not as a plain chat component.
  if (value.type === "string") return typeof value.value === "string" ? value.value : "";
  if (value.type === "compound" || value.type === "list") return componentText(value.value, seen);
  if (value.json !== undefined) {
    const parsed = typeof value.json === "string"
      ? (() => { try { return JSON.parse(value.json); } catch { return value.json; } })()
      : value.json;
    const text = componentText(parsed, seen);
    if (text) return text;
  }
  if (value.component !== undefined) {
    const text = componentText(value.component, seen);
    if (text) return text;
  }
  const parts = [];
  if (value.text !== undefined) parts.push(componentText(value.text, seen));
  else if (value.fallback !== undefined) parts.push(componentText(value.fallback, seen));
  else if (value.translate !== undefined) {
    const translated = componentText(value.translate, seen);
    parts.push(translated.replace(/^item\.minecraft\./, "").replace(/[._]/g, " "));
  } else if (value.keybind !== undefined) parts.push(componentText(value.keybind, seen));
  else if (value.selector !== undefined) parts.push(componentText(value.selector, seen));
  else if (value.nbt !== undefined) parts.push(componentText(value.nbt, seen));
  if (value.score && value.score.value !== undefined) parts.push(componentText(value.score.value, seen));
  if (value.with !== undefined) parts.push(componentText(value.with, seen));
  if (value.extra !== undefined) parts.push(componentText(value.extra, seen));
  if (parts.length) return parts.join("");
  if (value.value !== undefined) {
    const parsed = typeof value.value === "string"
      ? (() => { try { return JSON.parse(value.value); } catch { return value.value; } })()
      : value.value;
    const text = componentText(parsed, seen);
    if (text) return text;
  }
  try {
    const rendered = value.toString?.();
    if (typeof rendered === "string" && rendered !== "[object Object]") return rendered;
  } catch {}
  return "";
}

function itemLabel(item) {
  if (!item) return "";
  const raw = componentText(item.customName) || componentText(item.displayName)
    || (typeof item.name === "string" ? item.name : "");
  return raw.replace(/§[0-9a-fk-or]/gi, "").replace(/<[^>]*>/g, "")
    .replace(/\s+/g, " ").trim();
}

function menuFingerprint(window) {
  const title = plainText(componentText(window?.title));
  // Keep identity stable when toggles change their labels, materials or counts.
  const slots = (window?.slots || []).map((item, index) => item ? String(index) : "").join("|");
  return String(window?.type || "") + "|" + title + "|" + slots;
}

function isDecorativePane(item) {
  if (!item) return true;
  const name = String(item.name || "").toLowerCase();
  if (!(name.endsWith("glass_pane") || name === "glass" || name === "air")) return false;

  // Mineflayer's displayName is the vanilla translated item name even when the
  // stack has no custom name. Treat that default label as decorative; only a
  // genuinely custom label should make a glass pane part of the GUI sweep.
  const defaultLabel = name.split("_").filter(Boolean)
    .map(part => part.charAt(0).toUpperCase() + part.slice(1)).join(" ");
  const displayName = itemLabel({ displayName: item.displayName }).trim();
  const customName = componentText(item.customName).replace(/<[^>]*>/g, "").trim();
  const hasCustomLabel = Boolean(customName)
    || Boolean(displayName && displayName.toLowerCase() !== defaultLabel.toLowerCase());
  return !hasCustomLabel;
}

async function openGuiPath(bot, command, pathSlots) {
  try { if (bot.currentWindow) bot.closeWindow(bot.currentWindow); } catch {}
  await sleep(120);
  const opened = await invoke(bot, command, 850);
  let current = opened.window || bot.currentWindow;
  if (!current || !current.slots?.length) return null;
  for (const slot of pathSlots) {
    const item = current.slots?.[slot];
    if (!item) return null;
    const beforeFingerprint = menuFingerprint(current);
    try { await bot.clickWindow(slot, 0, 0); } catch { return null; }
    report.summary.menuNavigationClicks++;
    await sleep(350);
    const next = bot.currentWindow;
    if (!next || menuFingerprint(next) === beforeFingerprint) return null;
    current = next;
  }
  return bot.currentWindow || current;
}

async function sweepGuiRoot(bot, probe, coverage) {
  const maxDepth = Math.max(0, Math.min(5, Number(coverage.maxDepth ?? 3)));
  const maxMenus = Math.max(1, Math.min(100, Number(coverage.maxMenus ?? 30)));
  const maxButtons = Math.max(1, Math.min(1000, Number(coverage.maxButtons ?? 250)));
  const queue = [{ path: [], depth: 0 }];
  const visited = new Set();
  let buttons = 0;
  let menus = 0;
  let exhausted = false;

  while (queue.length) {
    if (menus >= maxMenus || buttons >= maxButtons) {
      exhausted = true;
      break;
    }
    const node = queue.shift();
    const window = await openGuiPath(bot, probe.command, node.path);
    if (!window) {
      check("gui-path-replay:" + probe.id + ":" + node.path.join("."), false, "could not reopen menu path " + JSON.stringify(node.path));
      continue;
    }
    const fingerprint = menuFingerprint(window);
    if (visited.has(fingerprint)) continue;
    visited.add(fingerprint);
    menus++;
    report.summary.menuStates++;
    const slots = (window.slots || []).map((item, slot) => ({ item, slot }))
      .filter(entry => entry.item && !isDecorativePane(entry.item))
      .map(entry => ({
        ...entry,
        label: itemLabel(entry.item) || String(entry.item.name || "unnamed"),
        itemName: String(entry.item.name || "")
      }));

    for (const candidate of slots) {
      if (buttons >= maxButtons) {
        exhausted = true;
        break;
      }
      const state = await openGuiPath(bot, probe.command, node.path);
      const item = state?.slots?.[candidate.slot];
      if (!state || !item) {
        check("gui-button-replay:" + probe.id + ":" + candidate.slot, false,
          "button disappeared while reopening menu path " + JSON.stringify(node.path));
        continue;
      }
      const label = itemLabel(item) || String(item.name || "unnamed");
      const customLabel = plainText(componentText(item.customName));
      const sameButton = label === candidate.label
        && (Boolean(customLabel) || String(item.name || "") === candidate.itemName);
      check("gui-button-identity-stable:" + probe.id + ":" + candidate.slot, sameButton,
        "Expected " + candidate.label + " (" + candidate.itemName + ") but found " + label + " (" + item.name + ")");
      if (!sameButton) continue;
      const fixture = (probe.buttonFixtures || []).find(value => {
        try { return new RegExp(value.labelPattern, "i").test(label); } catch { return false; }
      });
      if (unsafeAction.test(label) && !fixture) {
        check("gui-destructive-button-fixture:" + probe.id + ":" + candidate.slot, false,
          "Destructive/state-changing button requires an executable fixture: " + label);
        continue;
      }
      // A GUI inventory can contain preference toggles, module switches, and
      // other stateful controls whose item names do not reveal their action.
      // Never click an un-fixtured control just because its label is not in
      // the destructive-word denylist. Only follow clearly navigational
      // buttons; all other controls are inventoried without execution.
      const navigational = safeNavigation.test(label) && !unsafeAction.test(label);
      if (!fixture && !navigational) {
        report.interactions.push({
          id: probe.id, kind: "gui-button-inspected", command: probe.command,
          path: node.path, slot: candidate.slot, label, item: item.name,
          labelRaw: (() => { try { return JSON.stringify(item.customName ?? item.displayName ?? null); } catch { return "[unserializable]"; } })(),
          labelKeys: item.customName && typeof item.customName === "object" ? Object.keys(item.customName) : [],
          executed: false, reason: "non-navigation control requires an explicit fixture"
        });
        continue;
      }
      const beforeMessages = bot.qaMessages.length;
      const preCommandResults = [];
      if (fixture) {
        for (const command of fixture.preCommands || []) {
          preCommandResults.push(await rcon.send(command));
        }
      }
      try {
        await bot.clickWindow(candidate.slot, 0, 0);
      } catch (error) {
        check("gui-button-click:" + probe.id + ":" + candidate.slot, false, label + ": " + error.message);
        continue;
      }
      await sleep(Math.max(250, Math.min(5000, Number(fixture?.waitMs || 350))));
      buttons++;
      report.summary.menuButtons++;
      const after = bot.currentWindow || null;
      const processAlive = Boolean(serverProcess && serverProcess.exitCode === null && serverProcess.signalCode === null);
      const botAlive = Boolean(bot.entity);
      check("gui-button-handler-safe:" + probe.id + ":" + candidate.slot,
        processAlive && botAlive, label + "; serverAlive=" + processAlive + "; actorAlive=" + botAlive);

      if (fixture) {
        const messages = bot.qaMessages.slice(beforeMessages);
        const hasMessageExpectation = Boolean(fixture.expectedMessagePattern);
        const hasWindowExpectation = Boolean(fixture.expectedWindowPattern) || fixture.expectedWindowClosed === true;
        check("gui-button-fixture-has-observable-expectation:" + fixture.id,
          hasMessageExpectation || hasWindowExpectation,
          "Fixture needs expectedMessagePattern, expectedWindowPattern or expectedWindowClosed.");
        if (fixture.expectedMessagePattern) {
          check("gui-button-fixture-message:" + fixture.id,
            new RegExp(fixture.expectedMessagePattern, "i").test(plainText(messages.join("\n"))),
            messages.slice(-12).join(" | "));
        }
        if (fixture.expectedWindowPattern) {
          check("gui-button-fixture-window:" + fixture.id,
            Boolean(after && new RegExp(fixture.expectedWindowPattern, "i").test(plainText(componentText(after.title)))),
            plainText(componentText(after?.title)) || "no window");
        }
        if (fixture.expectedWindowClosed === true) {
          check("gui-button-fixture-window-closed:" + fixture.id, !after, String(after?.title || ""));
        }
        const postResults = [];
        for (const command of fixture.postCommands || []) postResults.push(await rcon.send(command));
        if (fixture.expectedPostCommandPattern) {
          check("gui-button-fixture-postcondition:" + fixture.id,
            new RegExp(fixture.expectedPostCommandPattern, "i").test(plainText(postResults.join("\n"))),
            postResults.join(" | "));
        }
      }

      report.interactions.push({
        id: fixture?.id || probe.id,
        kind: fixture ? "gui-button-fixture" : "gui-button",
        command: probe.command,
        path: node.path,
        slot: candidate.slot,
        label,
        item: item.name,
        preCommandResults,
        messages: bot.qaMessages.slice(beforeMessages, beforeMessages + 40),
        resultWindow: after ? String(after.title || "") : null
      });
      if (after?.slots?.length && node.depth < maxDepth && !unsafeAction.test(label)) {
        const nextFingerprint = menuFingerprint(after);
        if (!visited.has(nextFingerprint)) queue.push({ path: [...node.path, candidate.slot], depth: node.depth + 1 });
      }
      scanRuntimeLog();
      if (!processAlive || !botAlive) break;
    }
    if (exhausted) break;
  }

  if (queue.length) exhausted = true;
  check("gui-button-sweep-complete:" + probe.id, !exhausted,
    "menus=" + menus + "/" + maxMenus + ", buttons=" + buttons + "/" + maxButtons + ", remainingStates=" + queue.length);
  return { menus, buttons };
}

async function runGuiRoots(probes) {
  const admin = bots.find(bot => bot.username === "SourceQAAdmin");
  const guest = bots.find(bot => bot.username === "SourceQAGuest");
  const coverage = report.manifest?.guiCoverage || {};
  const openedRoots = [];

  // Verify every declared root before clicking any GUI controls. A sweep can
  // intentionally change settings/modules, so sweeping root A must not make
  // root B appear broken merely because root A changed its availability.
  for (const probe of probes || []) {
    const actor = probe.actor === "guest" ? guest : admin;
    const result = await invoke(actor, probe.command, 1000);
    const hasInventory = Boolean(result.window && result.window.slots?.length > 0);
    check("gui-open:" + probe.id, hasInventory, "no non-empty inventory from " + probe.command);
    if (probe.titlePattern) {
      check("gui-title:" + probe.id,
        Boolean(result.window && new RegExp(probe.titlePattern, "i").test(String(result.window.title || ""))),
        String(result.window?.title || ""));
    }
    report.summary.menuRoots++;
    if (hasInventory) openedRoots.push({ actor, probe });
    try { if (actor.currentWindow) actor.closeWindow(actor.currentWindow); } catch {}
    scanRuntimeLog();
  }

  // Only after all roots have been checked do we perform the interaction sweep.
  for (const { actor, probe } of openedRoots) {
    if (coverage.disabled === true) {
      warn("gui-button-sweep-disabled:" + probe.id, "GUI button sweep explicitly disabled by manifest.");
    } else {
      await sweepGuiRoot(actor, probe, coverage);
    }
    try { if (actor.currentWindow) actor.closeWindow(actor.currentWindow); } catch {}
    scanRuntimeLog();
  }
}

async function runFeatureProbes(probes) {
  for (const probe of probes || []) {
    const bot = bots.find(value => value.username === (probe.actor === "guest" ? "SourceQAGuest" : "SourceQAAdmin"));
    const result = await invoke(bot, probe.command, 800);
    if (probe.kind === "gui") {
      check("feature-gui:" + probe.id, Boolean(result.window && result.window.slots?.length), "expected GUI from " + probe.command);
      if (result.window) {
        report.summary.menuNavigationClicks += await crawlSafeNavigation(bot, result.window);
        try { bot.closeWindow(result.window); } catch {}
      }
    } else {
      const transcript = plainText(result.messages.join("\n"));
      report.interactions.push({
        id: probe.id,
        command: probe.command,
        actor: probe.actor || "admin",
        messages: result.messages.slice(0, 200),
        truncated: result.messages.length > 200
      });
      check("feature-dispatch:" + probe.id, !result.messages.some(message => /unknown command|unknown or incomplete command/i.test(message)), result.messages.slice(-10).join(" | "));

      const expected = probe.expect || {};
      if (expected.mustMatch) {
        check("feature-output-match:" + probe.id, new RegExp(expected.mustMatch, "i").test(transcript), transcript.slice(-6000));
      }
      if (expected.mustNotMatch) {
        check("feature-output-must-not-match:" + probe.id, !new RegExp(expected.mustNotMatch, "i").test(transcript), transcript.slice(-6000));
      }
      if (expected.noErrorsSummary) {
        const counts = [...transcript.matchAll(/(?:^|\D)(\d+)\s+(?:errors?|errores?)\b/gi)].map(match => Number(match[1]));
        check("feature-diagnostic-zero-errors:" + probe.id, counts.length > 0 && counts.every(count => count === 0), "reported error counts=" + JSON.stringify(counts) + "; transcript=" + transcript.slice(-8000));
      }
      if (Number.isInteger(expected.minMessageCount)) {
        check("feature-message-count:" + probe.id, result.messages.length >= expected.minMessageCount, "messages=" + result.messages.length);
      }
    }
    scanRuntimeLog();
  }
}

function replaceScenarioTokens(value, variables = {}) {
  let output = String(value ?? "")
    .replaceAll("{admin}", "SourceQAAdmin")
    .replaceAll("{guest}", "SourceQAGuest");
  for (const [name, value] of Object.entries(variables)) {
    output = output.replaceAll("{" + name + "}", String(value));
  }
  if (output.includes("{ticketId}") || output.includes("{reportId}")) throw new Error("Scenario identifier was not captured.");
  return output;
}

async function runScenarios(scenarios) {
  const actors = new Map(bots.map(bot => [bot.username, bot]));
  for (const scenario of scenarios || []) {
    const cleanupCommands = Array.isArray(scenario.cleanupCommands) ? scenario.cleanupCommands : [];
    const variables = { admin: "SourceQAAdmin", guest: "SourceQAGuest" };
    const scenarioEvidence = { id: scenario.id, setup: [], steps: [], cleanup: [], variables };
    report.interactions.push({ id: scenario.id, kind: "scenario", evidence: scenarioEvidence });
    try {
      check("scenario-id:" + scenario.id, Boolean(scenario.id), "scenario id is required");
      check("scenario-steps:" + scenario.id, Array.isArray(scenario.steps) && scenario.steps.length > 0, "scenario needs executable steps");
      for (const raw of scenario.setupCommands || []) {
        const command = replaceScenarioTokens(raw, variables);
        const output = await rcon.send(command);
        scenarioEvidence.setup.push({ command, output });
        check("scenario-setup:" + scenario.id + ":" + scenarioEvidence.setup.length,
          !/unknown command|error|failed|exception/i.test(output), output);
      }

      for (let index = 0; index < (scenario.steps || []).length; index++) {
        const step = scenario.steps[index];
        const stepId = scenario.id + ":" + (step.id || (index + 1));
        const waitMs = Math.max(100, Math.min(10000, Number(step.waitMs || 650)));
        if (step.rcon) {
          const command = replaceScenarioTokens(step.rcon, variables);
          const output = await rcon.send(command);
          scenarioEvidence.steps.push({ id: stepId, type: "rcon", command, output });
          if (step.expectedRconPattern) {
            check("scenario-rcon-output:" + stepId,
              new RegExp(step.expectedRconPattern, "i").test(output), output);
          }
          if (step.capture) {
            const match = output.match(new RegExp(step.capture.pattern, "i"));
            const captured = match ? (match[Number(step.capture.group || 1)] ?? match[0]) : null;
            check("scenario-capture:" + stepId, captured !== null, output.slice(-5000));
            if (captured !== null) variables[step.capture.name] = captured;
          }
          if (step.mustNotMatch) {
            check("scenario-rcon-negative:" + stepId,
              !new RegExp(step.mustNotMatch, "i").test(output), output);
          }
          continue;
        }

        const actorName = step.actor === "guest" ? "SourceQAGuest" : "SourceQAAdmin";
        const bot = actors.get(actorName);
        check("scenario-actor:" + stepId, Boolean(bot), actorName);
        if (!bot || !step.command) continue;
        const command = replaceScenarioTokens(step.command, variables);
        const before = bot.qaMessages.length;
        const target = step.target ? actors.get(step.target === "guest" ? "SourceQAGuest" : "SourceQAAdmin") : null;
        const targetBefore = target ? target.qaMessages.length : 0;
        const result = await invoke(bot, command, waitMs);
        const transcript = result.messages.join("\n");
        const targetTranscript = target ? plainText(target.qaMessages.slice(targetBefore).join("\n")) : "";
        scenarioEvidence.steps.push({
          id: stepId,
          type: "player-command",
          actor: actorName,
          target: target?.username || null,
          command,
          messages: result.messages.slice(0, 80),
          targetMessages: target ? target.qaMessages.slice(targetBefore, targetBefore + 80) : [],
          windowTitle: result.window ? String(result.window.title || "") : null
        });

        check("scenario-command-known:" + stepId,
          !result.messages.some(message => /unknown command|unknown or incomplete command/i.test(message)),
          result.messages.slice(-6).join(" | "));
        if (step.expectedMessagePattern) {
          check("scenario-message:" + stepId,
            new RegExp(step.expectedMessagePattern, "i").test(transcript),
            result.messages.slice(-12).join(" | "));
        }
        if (step.capture) {
          const captureSource = step.capture.source === "target" ? targetTranscript : transcript;
          const match = captureSource.match(new RegExp(step.capture.pattern, "i"));
          const captured = match ? (match[Number(step.capture.group || 1)] ?? match[0]) : null;
          check("scenario-capture:" + stepId, captured !== null, captureSource.slice(-5000));
          if (captured !== null) variables[step.capture.name] = captured;
        }
        if (step.mustNotMatch) {
          check("scenario-negative-message:" + stepId,
            !new RegExp(step.mustNotMatch, "i").test(transcript),
            result.messages.slice(-12).join(" | "));
        }
        if (step.expectedTargetMessagePattern) {
          check("scenario-target-message:" + stepId,
            Boolean(target && new RegExp(step.expectedTargetMessagePattern, "i").test(targetTranscript)),
            targetTranscript.slice(-5000));
        }

        if (Number.isFinite(Number(step.expectedActorDistanceToTargetMax))) {
          const actorPosition = bot.entity?.position;
          const targetPosition = target?.entity?.position;
          const distance = actorPosition && targetPosition ? actorPosition.distanceTo(targetPosition) : Number.POSITIVE_INFINITY;
          check("scenario-actor-distance:" + stepId,
            distance <= Number(step.expectedActorDistanceToTargetMax),
            "distance=" + distance + ", max=" + step.expectedActorDistanceToTargetMax);
          scenarioEvidence.steps.push({ id: stepId, actorDistanceToTarget: distance });
        }
        if (step.expectedWindowPattern) {
          check("scenario-window:" + stepId,
            Boolean(result.window && new RegExp(step.expectedWindowPattern, "i").test(String(result.window.title || ""))),
            String(result.window?.title || "no window"));
        }
        if (step.expectedWindowClosed === true) {
          check("scenario-window-closed:" + stepId, !result.window, String(result.window?.title || ""));
        }
        if (step.expectNoInternalError !== false) {
          check("scenario-no-internal-error:" + stepId,
            !/internal error|errors\\.internal|exception executing|an internal error occurred/i.test(transcript),
            transcript.slice(-4000));
        }
        if (result.window && step.closeWindow !== false) {
          try { bot.closeWindow(result.window); } catch {}
        }
        scanRuntimeLog();
      }
    } catch (error) {
      check("scenario-execution:" + scenario.id, false, error?.stack || String(error));
    } finally {
      for (const raw of cleanupCommands) {
        const command = replaceScenarioTokens(raw, variables);
        try {
          const output = await rcon.send(command);
          scenarioEvidence.cleanup.push({ command, output });
          check("scenario-cleanup:" + scenario.id + ":" + scenarioEvidence.cleanup.length,
            !/unknown command|error|failed|exception/i.test(output), output);
        } catch (error) {
          check("scenario-cleanup:" + scenario.id + ":exception", false, error?.message || String(error));
        }
      }
      for (const step of scenario.cleanupSteps || []) {
        const actorName = step.actor === "guest" ? "SourceQAGuest" : "SourceQAAdmin";
        const bot = actors.get(actorName);
        if (!bot || !step.command) {
          check("scenario-cleanup-step-actor:" + scenario.id, false, actorName);
          continue;
        }
        try {
          const command = replaceScenarioTokens(step.command, variables);
          const result = await invoke(bot, command, Math.max(200, Math.min(3000, Number(step.waitMs || 350))));
          scenarioEvidence.cleanup.push({
            actor: actorName,
            command,
            messages: result.messages.slice(0, 40)
          });
          check("scenario-cleanup-step-known:" + scenario.id + ":" + scenarioEvidence.cleanup.length,
            !result.messages.some(message => /unknown command|unknown or incomplete command/i.test(message)),
            result.messages.slice(-6).join(" | "));
        } catch (error) {
          check("scenario-cleanup-step:" + scenario.id + ":exception", false, error?.message || String(error));
        }
      }
    }
  }
}

async function soak(runtime) {
  const desired = Math.max(2, Math.min(32, Number(runtime.bots || 8)));
  for (let i = bots.length; i < desired; i++) {
    const username = "SourceQALoad" + String(i + 1).padStart(2, "0");
    bots.push(await createBot(username));
    await sleep(300);
  }
  report.summary.players = bots.length;
  const duration = Math.max(30, Math.min(900, Number(runtime.durationSeconds || 60)));
  const started = Date.now();
  while (Date.now() - started < duration * 1000) {
    const raw = execFileSync("ps", ["-p", String(serverProcess.pid), "-o", "%cpu=,rss="], { encoding: "utf8" }).trim();
    const values = raw.split(/\s+/).map(Number);
    const metric = {
      at: new Date().toISOString(), cpuPercent: values[0],
      rssMb: Number((values[1] / 1024).toFixed(1)),
      onlineBots: bots.filter(bot => Boolean(bot.entity)).length
    };
    report.metrics.push(metric);
    check("load-connectivity:" + report.metrics.length, metric.onlineBots >= Math.ceil(desired * 0.9), JSON.stringify(metric));
    if (runtime.maxRssMb) check("load-memory:" + report.metrics.length, metric.rssMb <= Number(runtime.maxRssMb), JSON.stringify(metric));
    await sleep(5000);
  }
  let listResult = await rcon.send("minecraft:list");
  let listText = plainText(listResult);
  if (!/(?:players online|jugadores conectados|jugadores en l[ií]nea)/i.test(listText)) {
    const fallbackList = await rcon.send("list");
    const fallbackText = plainText(fallbackList);
    if (/(?:players online|jugadores conectados|jugadores en l[ií]nea)/i.test(fallbackText)) {
      listResult = fallbackList;
      listText = fallbackText;
    }
  }
  check("load-server-player-count",
    /(?:players online|jugadores conectados|jugadores en l[ií]nea)/i.test(listText) && /\\d+/.test(listText),
    listText || listResult);
  report.checks.push({ name: "sustained-synthetic-player-load", passed: true, details: desired + " clients for " + duration + " seconds" });
  report.summary.passed++;
}

async function stopServer() {
  if (rcon) {
    try { await rcon.send("save-all flush"); } catch {}
    try { await rcon.send("stop"); } catch {}
    try { await rcon.end(); } catch {}
    rcon = null;
  }
  if (serverProcess) {
    const process = serverProcess;
    await Promise.race([new Promise(resolve => process.once("close", resolve)), sleep(30000)]);
    if (process.exitCode === null && process.signalCode === null) {
      process.kill("SIGTERM");
      await sleep(1500);
      if (process.exitCode === null && process.signalCode === null) process.kill("SIGKILL");
    }
    serverProcess = null;
  }
}

async function validateStatic(manifest) {
  check("runner-contract-version", manifest.runnerContract === 2, "Set runnerContract: 2 after inventorying commands, features and GUI coverage.");
  const descriptorPath = path.join(workspace, manifest.descriptor);
  check("descriptor-exists", fs.existsSync(descriptorPath), manifest.descriptor);
  const descriptor = parseYaml(fs.readFileSync(descriptorPath, "utf8"));
  check("descriptor-plugin-name", norm(descriptor.name) === norm(manifest.pluginName), descriptor.name);
  check("descriptor-main-class", Boolean(descriptor.main), "plugin.yml main class required");
  check("descriptor-api-version", Boolean(descriptor["api-version"]), "plugin.yml api-version required");
  const descriptorCommands = descriptor.commands || {};
  const programmaticCommands = manifest.commandCoverage?.programmaticCommands || {};
  const additionalAliases = manifest.commandCoverage?.additionalAliases || [];
  check("additional-command-aliases-valid",
    Array.isArray(additionalAliases) && additionalAliases.every(alias => /^[a-z0-9_-]+$/i.test(String(alias))),
    JSON.stringify(additionalAliases));
  check("additional-command-aliases-unique",
    new Set(additionalAliases.map(alias => String(alias).toLowerCase())).size === additionalAliases.length,
    JSON.stringify(additionalAliases));
  const hasDescriptorCommands = Object.keys(descriptorCommands).length > 0;
  const programmaticMode = manifest.commandCoverage?.source === "programmatic";
  const commands = hasDescriptorCommands ? descriptorCommands : (programmaticMode ? programmaticCommands : {});
  check("command-inventory-source", hasDescriptorCommands || programmaticMode,
    "Commands must be declared in plugin.yml or explicitly inventoried as programmatic.");
  check("all-commands-covered", manifest.commandCoverage?.enumerateAll === true,
    "Every descriptor or programmatic command must be enumerated.");
  check("commands-present", Object.keys(commands).length > 0,
    hasDescriptorCommands ? "plugin.yml has no commands" : "programmatic command inventory is empty");
  if (!hasDescriptorCommands) {
    check("programmatic-command-inventory-enabled", programmaticMode && Object.keys(programmaticCommands).length > 0,
      "This plugin uses dynamic CommandMap registration; list every command and alias in commandCoverage.programmaticCommands.");
  }
  const permissions = descriptor.permissions || {};
  check("all-permissions-audited", manifest.permissionCoverage?.auditAllDeclared === true, "auditAllDeclared must be true");
  const validDefaults = new Set(["true", "false", "op", "not op"]);
  const graph = new Map();
  for (const [node, metadata] of Object.entries(permissions)) {
    const def = norm(metadata?.default);
    check("permission-default:" + node, validDefaults.has(def), def || "(missing)");
    const hasDescription = Boolean(String(metadata?.description || "").trim());
    if (manifest.permissionCoverage?.requireDescriptions === true) {
      check("permission-description:" + node, hasDescription, "description required by manifest policy");
    } else if (!hasDescription) {
      warn("permission-description-optional:" + node, "plugin.yml descriptions are optional on Bukkit; add one for operator documentation quality.");
    }
    graph.set(node, Object.keys(metadata?.children || {}));
  }
  const implicitChildPatterns = (manifest.permissionCoverage?.allowImplicitChildren || []).map(value => new RegExp(value));
  for (const [node, children] of graph) {
    for (const child of children) {
      if (graph.has(child)) {
        check("permission-child:" + node + ":" + child, true, "declared child permission");
      } else if (implicitChildPatterns.some(pattern => pattern.test(child))) {
        warn("permission-child-implicit:" + node + ":" + child, "explicitly allowed implicit child permission pattern.");
      } else if (manifest.permissionCoverage?.requireAllChildrenDeclared === true) {
        check("permission-child:" + node + ":" + child, false, "undefined child permission");
      } else {
        warn("permission-child-implicit:" + node + ":" + child, "child is not separately declared; declare it or add an explicit allow pattern if intentional.");
      }
    }
  }
  const visiting = new Set(), visited = new Set();
  function visit(node) {
    if (visiting.has(node)) throw new Error("Permission inheritance cycle at " + node);
    if (visited.has(node)) return;
    visiting.add(node);
    for (const child of graph.get(node) || []) visit(child);
    visiting.delete(node);
    visited.add(node);
  }
  for (const node of graph.keys()) visit(node);
  check("permission-inheritance-acyclic", true, graph.size + " permission nodes");
  for (const [name, metadata] of Object.entries(commands)) {
    if (metadata?.permission) check("command-permission-defined:" + name, graph.has(metadata.permission), metadata.permission);
    const aliases = Array.isArray(metadata?.aliases) ? metadata.aliases : metadata?.aliases ? [metadata.aliases] : [];
    check("command-aliases-valid:" + name, aliases.every(alias => /^(?:[a-z0-9_-]+|\?)$/i.test(String(alias))), JSON.stringify(aliases));
  }
  let yamlCount = 0;
  for (const root of manifest.yamlRoots || [path.posix.dirname(manifest.descriptor)]) {
    const base = path.join(workspace, root);
    const files = await fg(["**/*.yml", "**/*.yaml"], { cwd: base, onlyFiles: true, dot: false });
    for (const file of files) {
      const absolute = path.join(base, file);
      try {
        parseYaml(fs.readFileSync(absolute, "utf8"));
        yamlCount++;
      } catch (error) {
        throw new Error("Invalid YAML resource " + path.relative(workspace, absolute) + ": " + (error?.message || error));
      }
    }
  }
  check("all-yaml-resources-parse", yamlCount > 0, yamlCount + " files");
  const probes = manifest.featureProbes || [];
  const ids = new Set();
  for (const probe of probes) {
    check("feature-probe-unique:" + probe.id, !ids.has(probe.id), probe.id);
    ids.add(probe.id);
    check("feature-probe-command:" + probe.id, typeof probe.command === "string" && probe.command.startsWith("/"), probe.command);
    check("feature-probe-kind:" + probe.id, ["gui", "dispatch"].includes(probe.kind), probe.kind);
  }
  check("feature-inventory-not-empty", Array.isArray(manifest.features) && manifest.features.length > 0, "feature inventory required");
  for (const feature of manifest.features || []) {
    check("feature-has-executable-probe:" + feature.id, Array.isArray(feature.probes) && feature.probes.length > 0 && feature.probes.every(id => ids.has(id)), JSON.stringify(feature.probes));
  }
  check("runtime-load-settings", Number(manifest.runtime?.bots || 0) >= 2 && Number(manifest.runtime?.durationSeconds || 0) >= 30, "at least two clients and 30 seconds required");
  const scenarioIds = new Set();
  for (const scenario of manifest.scenarios || []) {
    check("scenario-id-unique:" + scenario.id, Boolean(scenario.id) && !scenarioIds.has(scenario.id), scenario.id);
    scenarioIds.add(scenario.id);
    check("scenario-has-steps:" + scenario.id, Array.isArray(scenario.steps) && scenario.steps.length > 0, "scenario needs steps");
    if (scenario.stateChanges === true) {
      check("scenario-has-cleanup:" + scenario.id,
        (scenario.cleanupCommands || []).length + (scenario.cleanupSteps || []).length > 0,
        "State-changing scenarios must declare RCON cleanupCommands or player cleanupSteps.");
    }
  }
  return { descriptor, commands };
}

async function validateJar(manifest, descriptor) {
  const matches = await fg(manifest.artifactGlob, { cwd: workspace, onlyFiles: true });
  const jars = matches.filter(file => file.endsWith(".jar") && !file.endsWith("-original.jar"));
  check("exactly-one-candidate-jar", jars.length === 1, jars.join(", "));
  const jar = path.resolve(workspace, jars[0]);
  check("candidate-jar-not-empty", fs.statSync(jar).size > 10000, fs.statSync(jar).size + " bytes");
  const entries = execFileSync("unzip", ["-Z1", jar], { encoding: "utf8" }).split(/\r?\n/);
  check("final-jar-contains-plugin-yml", entries.includes("plugin.yml"), "plugin.yml missing");
  const packaged = parseYaml(execFileSync("unzip", ["-p", jar, "plugin.yml"], { encoding: "utf8" }));
  check("jar-plugin-name-matches", norm(packaged.name) === norm(descriptor.name), packaged.name);
  check("jar-main-class-matches", packaged.main === descriptor.main, packaged.main);
  const sourceCommands = Object.keys(descriptor.commands || {}).sort();
  const jarCommands = Object.keys(packaged.commands || {}).sort();
  check("jar-command-table-matches", JSON.stringify(sourceCommands) === JSON.stringify(jarCommands), "source=" + sourceCommands.length + ", jar=" + jarCommands.length);
  const sourcePermissions = Object.keys(descriptor.permissions || {}).sort();
  const jarPermissions = Object.keys(packaged.permissions || {}).sort();
  check("jar-permission-table-matches", JSON.stringify(sourcePermissions) === JSON.stringify(jarPermissions), "source=" + sourcePermissions.length + ", jar=" + jarPermissions.length);
  return jar;
}

async function downloadPaper(version, directory) {
  fs.mkdirSync(directory, { recursive: true });
  const metadata = execFileSync("curl", [
    "-fsSL", "--retry", "4", "--retry-delay", "2",
    "-H", "User-Agent: MineSource-ProductionAssurance/1.0 (https://github.com/Mine-Source/Source-Core)",
    "https://fill.papermc.io/v3/projects/paper/versions/" + version + "/builds?channel=STABLE&limit=1"
  ], { encoding: "utf8" });
  const build = JSON.parse(metadata).find(item => item.channel === "STABLE");
  const download = build?.downloads?.["server:default"];
  check("paper-stable-build-metadata", Boolean(download?.url && download?.checksums?.sha256), String(build?.id || "no stable build"));
  const jar = path.join(directory, "paper.jar");
  execFileSync("curl", ["-fL", "--retry", "4", "--retry-delay", "2", download.url, "-o", jar], { stdio: "inherit" });
  const sha = execFileSync("sha256sum", [jar], { encoding: "utf8" }).split(/\s+/)[0];
  check("paper-sha256-verified", sha === download.checksums.sha256, "expected=" + download.checksums.sha256 + ", actual=" + sha);
  return jar;
}

async function main(manifest) {
  report.plugin = { name: manifest.pluginName, repository: process.env.GITHUB_REPOSITORY || "local", descriptor: manifest.descriptor };
  report.manifest = { guiCoverage: manifest.guiCoverage || {} };
  const { descriptor, commands } = await validateStatic(manifest);
  const pluginJar = await validateJar(manifest, descriptor);
  const workDir = path.join(workspace, ".source-qa");
  fs.rmSync(workDir, { recursive: true, force: true });
  fs.mkdirSync(workDir, { recursive: true });
  const paperJar = await downloadPaper(manifest.runtime?.paperVersion || "1.21.11", workDir);
  const serverDir = path.join(workDir, "runtime");
  fs.mkdirSync(serverDir, { recursive: true });
  startServer(serverDir, paperJar, pluginJar, manifest.pluginName);
  await waitForServer(manifest.pluginName);
  rcon = await connectRcon();
  const namespace = norm(descriptor.name).replace(/[^a-z0-9_-]/g, "");
  const dataDir = path.join(serverDir, "plugins", manifest.dataDirectory || descriptor.name);
  check("plugin-data-directory-created", fs.existsSync(dataDir), dataDir);
  await rcon.send("op SourceQAAdmin");
  bots.push(await createBot("SourceQAAdmin"));
  bots.push(await createBot("SourceQAGuest"));
  await verifyRuntimeCommandInventory(
    bots.find(bot => bot.username === "SourceQAAdmin"),
    namespace,
    commands,
    manifest.commandCoverage?.additionalAliases || []
  );
  await dispatchCommands(commands, descriptor, namespace);

  // Run stateful player scenarios before GUI crawling. The GUI sweep intentionally
  // clicks controls to inspect handlers; those controls can persist player settings
  // (for example /togglemsg), which would contaminate later scenario preconditions.
  await runScenarios(manifest.scenarios || []);
  await runFeatureProbes(manifest.featureProbes || []);
  await runGuiRoots(manifest.guiRoots || []);
  await soak(manifest.runtime || {});
  scanRuntimeLog();
  await disconnectBots();
  await stopServer();
  const filesBefore = fs.existsSync(dataDir) ? await fg("**/*", { cwd: dataDir, onlyFiles: true }) : [];
  check("plugin-data-directory-survives-stop", fs.existsSync(dataDir), dataDir);
  startServer(serverDir, paperJar, pluginJar, manifest.pluginName);
  await waitForServer(manifest.pluginName);
  rcon = await connectRcon();
  const filesAfter = fs.existsSync(dataDir) ? await fg("**/*", { cwd: dataDir, onlyFiles: true }) : [];
  check("plugin-data-directory-survives-restart", fs.existsSync(dataDir), dataDir);
  if (filesBefore.length) check("plugin-data-files-preserved", filesBefore.every(file => filesAfter.includes(file)), "before=" + filesBefore.length + ", after=" + filesAfter.length);
  await rcon.send("op SourceQAAdmin");
  bots.push(await createBot("SourceQAAdmin"));
  if ((manifest.guiRoots || []).length) {
    const root = manifest.guiRoots[0];
    const result = await invoke(bots[0], root.command, 900);
    check("post-restart-gui-operational", Boolean(result.window && result.window.slots?.length), root.command);
    try { if (bots[0].currentWindow) bots[0].closeWindow(bots[0].currentWindow); } catch {}
  }
  scanRuntimeLog();
  if (report.summary.failed > 0) { const failed = report.checks.filter(item => !item.passed); console.error("FAILED ASSERTIONS (" + failed.length + "):"); for (const item of failed) console.error(" - " + item.name + ": " + item.details); throw new Error("Common assurance recorded " + report.summary.failed + " failed assertions; review the report for all findings."); }
}

let fatalError = null;
try {
  if (!manifestPath || !fs.existsSync(manifestPath)) throw new Error("Usage: assurance.mjs <manifest.json>");
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
  await main(manifest);
} catch (error) {
  fatalError = error;
  report.error = error?.stack || String(error);
  report.summary.failed++;
} finally {
  try { await disconnectBots(); } catch {}
  try { await stopServer(); } catch {}
  report.finishedAt = new Date().toISOString();
  report.summary.total = report.summary.passed + report.summary.failed;
  report.summary.result = fatalError ? "FAIL" : "PASS";
  fs.writeFileSync(path.join(workspace, "production-assurance-report.json"), JSON.stringify(report, null, 2) + "\n");
  if (fatalError) {
    console.error(report.error);
    console.error("Inspect production-assurance-report.json and .source-qa/server.log.");
  } else {
    console.log("Production assurance passed: " + report.summary.passed + " checks; " + report.summary.commands + " commands; " + report.summary.players + " clients.");
  }
}
if (fatalError) process.exitCode = 1;
