# Configuración explicada

SourceCore se puede configurar desde el juego o editando YAML. Para la mayoría de administradores, la GUI es la opción recomendada.

## 1. Configurar desde el juego

Abre:

```
/sourcecore
/sourcecore settings
```

Desde los menús puedes cambiar módulos, categorías, perfiles, límites, listas, idiomas y copias de seguridad.

### Cómo se editan los valores

- Interruptor: clic para activar o desactivar.
- Número: clic izquierdo para subir y clic derecho para bajar.
- Número escrito: Mayús + clic izquierdo, escribe el valor en el chat.
- Restablecer: Mayús + clic derecho.
- Opción: clic para pasar a la siguiente alternativa.

Los cambios de la GUI quedan pendientes hasta guardarlos. SourceCore valida los valores y crea una copia de seguridad antes de guardar. Los ajustes marcados como **requieren reinicio** no se aplican completamente en caliente.

## 2. Dónde están los archivos

| Archivo | Para qué sirve | ¿Reinicio? |
|---|---|---|
| `config.yml` | Idioma, mensajes, comandos, utilidades, preferencias, AFK, sentarse y protección | Depende del ajuste; sigue el aviso del editor |
| `modules.yml` | Activar o desactivar módulos | Se administra preferentemente desde el panel de módulos |
| `menus.yml` | Distribución visual de los menús | Recarga para volver a leerlo |
| `performance.yml` | Monitor, alertas, análisis, limpieza y recomendaciones | Algunos cambios pueden requerir reinicio; consulta el editor |
| `limits.yml` | Límites de entidades, objetos, redstone y bloques | Depende del ajuste; prueba después de recargar |
| `storage.yml` | Archivo y opciones SQLite | **Sí, reinicio obligatorio** |
| `lang/es_ES.yml` | Mensajes en español | Recarga |
| `lang/en_US.yml` | Mensajes en inglés | Recarga |

Después de editar un YAML manualmente, ejecuta `/sourcecore reload` si el ajuste admite recarga. Si el panel indica que requiere reinicio, reinicia el servidor. No edites los archivos mientras el servidor está guardando cambios.

## 3. Reglas YAML básicas

YAML depende de los espacios. Usa espacios, no tabuladores, y conserva la indentación.

Correcto:

```yaml
afk:
  timeout-seconds: 300
  broadcast: true
```

Incorrecto:

```yaml
afk:
timeout-seconds: 300
broadcast: yes
```

Valores frecuentes:
- `true` / `false`: activar o desactivar.
- `300`: número entero.
- `3.0`: número decimal.
- `[]`: lista vacía.
- `{}`: mapa vacío.
- `#`: comentario; no forma parte del valor.

Haz una copia del archivo antes de editarlo. Un YAML mal formado puede impedir cargar esa configuración.

## 4. config.yml

### Idioma

```yaml
language:
  default: es_ES
  enabled:
    - es_ES
    - en_US
```

- `default`: idioma usado cuando un jugador no tiene una preferencia propia.
- `enabled`: idiomas que pueden seleccionar los jugadores.

### Mensajes y copias

```yaml
messages:
  sounds: true
  actionbar: true

backups:
  keep: 10
```

Los sonidos y la barra de acción son preferencias globales del plugin. `backups.keep` controla cuántas copias se conservan por archivo de configuración.

### Comandos integrados

```yaml
commands:
  override-builtin: false
```

Déjalo en `false` salvo que quieras deliberadamente que SourceCore sustituya comandos integrados del servidor con el mismo nombre, como `/help` o `/list`. Si otro comando ocupa el nombre, SourceCore dispone de su namespace, por ejemplo `/sourcecore:help`. Esta opción no está pensada para reemplazar comandos de otros plugins.

### Utilidades de jugador

```yaml
player-utilities:
  speed-max: 10
  heal:
    restore-food: true
    extinguish: true
    clear-negative-effects: true
  feed:
    saturation: 5
  repair:
    include-armor: true
```

- `speed-max`: máximo permitido para el comando de velocidad.
- `heal`: controla si curar también restaura comida, apaga fuego y elimina efectos negativos.
- `feed.saturation`: saturación añadida al alimentar.
- `repair.include-armor`: incluye armadura al usar reparación total.

No subas los valores máximos sin probar el impacto en el equilibrio del servidor.

### Información de jugadores

```yaml
player-info:
  near:
    default-radius: 100
    max-radius: 500
```

Radio predeterminado y máximo para buscar jugadores cercanos.

### Preferencias personales

```yaml
preferences:
  allow-time: true
  allow-weather: true
  allow-hide-players: true
  allow-language: true
```

Cada opción permite o impide que los jugadores utilicen esa preferencia personal.

### AFK

```yaml
afk:
  timeout-seconds: 300
  check-interval-seconds: 5
  broadcast: true
  exempt-creative: false
  exempt-spectator: true
  exempt-vehicle: false
  detect-rotation: true
  visual:
    tab-prefix: true
```

Ejemplo: con `timeout-seconds: 300`, el jugador pasa a AFK tras cinco minutos sin actividad detectada. `check-interval-seconds` determina cada cuánto se revisa. Evita intervalos extremadamente bajos sin motivo.

### Sentarse

```yaml
interactions:
  sit:
    require-sneak: false
    require-empty-hand: true
    slabs: true
    max-distance: 3.0
    y-offset: -0.35
    extra-materials: []
    disabled-worlds: []
```

- `require-sneak`: exige agacharse.
- `require-empty-hand`: exige mano vacía.
- `slabs`: permite sentarse en losas.
- `max-distance`: distancia máxima de interacción.
- `y-offset`: ajuste vertical visual; conserva un valor cercano al predeterminado.
- `extra-materials`: materiales adicionales por nombre Bukkit/Paper.
- `disabled-worlds`: mundos donde se desactiva.

No añadas materiales arbitrarios sin comprobar que son superficies adecuadas.

### Protección de acciones

```yaml
protection:
  log-to-console: true
  notify-staff: true
  rate-limits:
    enabled: true
    interact: 40
    inventory-click: 60
    drop: 30
    command: 10
    block-place: 40
  ender-pearls:
    cooldown-seconds: 0
    block-endermites: false
    disabled-worlds: []
  items:
    detect-oversized: true
    split-oversized: true
```

Los valores de rate limit representan tasas sostenidas por segundo y jugador; la capacidad inicial de ráfaga equivale al límite. Si reduces demasiado los números, puedes bloquear acciones legítimas de jugadores rápidos. Ajusta gradualmente y observa los avisos. El cooldown de perlas está expresado en segundos. La protección de ítems detecta pilas de tamaño anómalo y puede dividirlas para evitar perder unidades.

## 5. modules.yml

Cada módulo se activa de forma independiente. Los valores iniciales son:

```yaml
modules:
  player-utilities: true
  player-info: true
  preferences: true
  afk: true
  interactions: true
  server-utilities: true
  guide: true
  performance: true
  entity-limiter: true
  item-stacking: true
  mob-stacking: false
  redstone-limiter: true
  block-limiter: false
  cleanup: true
  protection: true
```

Ejemplo: para desactivar el sistema AFK, cambia `afk: true` por `afk: false` o usa el panel. Al desactivar un módulo, SourceCore debe liberar sus comandos, listeners y tareas. No desactives módulos editando el archivo mientras el servidor está activo.

## 6. performance.yml

Configuración inicial de referencia:

```yaml
profile: general-purpose
monitor:
  sample-interval-ticks: 100
  history-samples: 120
alerts:
  enabled: true
  window-samples: 3
  tps-warn: 17.0
  tps-critical: 12.0
  mspt-warn: 45.0
  gc-warn-percent: 10.0
  heap-warn-percent: 90.0
  cooldown-seconds: 300
  notify-staff: true
  log-to-database: true
analyzer:
  hotspot-min-entities: 100
  chunks-per-player-warn: 900
  item-warn-count: 1000
  tracker-cycle-ticks: 40
  tracker-budget-micros: 750
  tracker-populate-budget-micros: 1000
cleanup:
  protect-valuable-items: true
  item-min-age-seconds: 60
  confirm-timeout-seconds: 60
  protect-near-players-radius: 32.0
  batch-size: 200
  exclude-items: []
  auto:
    enabled: false
    interval-minutes: 30
    countdown-seconds: 30
    world: ""
    items: true
    mobs: [HOSTILE]
```

- El monitor conserva muestras en memoria; 100 ticks equivalen a unos cinco segundos.
- Las alertas evalúan la media de una ventana de muestras, no un único instante.
- Los presupuestos del tracker limitan el trabajo de reconciliación por tick; no son una garantía de TPS.
- La limpieza manual siempre requiere vista previa y confirmación. La limpieza automática es opcional y está desactivada por defecto; si se habilita, usa el mismo escaneo acotado, protecciones y ejecución por lotes. Su activación también está disponible desde el menú de Limpieza segura; intervalo, countdown y mundo se ajustan en YAML.
- cleanup.auto.world limita la limpieza automática a un mundo cargado; vacío significa todos los mundos cargados. El aviso se envía antes de ejecutar la limpieza.
- Si la vista previa supera el límite poka-yoke, la limpieza automática se omite en lugar de ejecutar una limpieza parcial.
- Las recomendaciones de optimización son sugerencias, no una prueba de que una opción sea la causa del lag.

### Ejemplo: reducir la frecuencia de muestreo

```yaml
monitor:
  sample-interval-ticks: 200
  history-samples: 120
```

200 ticks son aproximadamente diez segundos. Tendrás menos muestras por unidad de tiempo. No cambies esto para intentar arreglar un lag que aún no has diagnosticado.

## 7. limits.yml

### EntityLimiter

```yaml
entity-limiter:
  per-chunk:
    categories:
      HOSTILE: 80
      ANIMAL: 80
      WATER: 40
      AMBIENT: 20
      OTHER_LIVING: 80
    types: {}
  per-radius:
    radius: 32
    categories: {}
    types: {}
  per-world:
    default: {}
    worlds: {}
    types: {}
  disabled-worlds: []
  limited-spawn-reasons:
    - NATURAL
  exempt-types: []
```

- Los límites por tipo exacto tienen prioridad sobre los de categoría.
- Los límites por mundo permiten excepciones por mundo.
- Un valor `0` explícito desactiva ese límite concreto y puede anular una herencia.
- Por defecto solo se consideran apariciones naturales. Spawners, crianza, huevos, comandos y otros motivos no se limitan salvo que los añadas.
- El recuento por radio es conservador por chunks: puede incluir chunks que solo intersectan el círculo.

Ejemplo de excepción por mundo (ajusta el nombre al mundo real):

```yaml
per-world:
  default:
    HOSTILE: 80
  worlds:
    recursos:
      HOSTILE: 0
```

Esto desactiva el límite heredado de hostiles en el mundo `recursos`. No significa que se desactiven todos los límites de entidades de ese mundo.

### MobStacking

`mob-stacking` está desactivado por defecto porque cambia el comportamiento de las criaturas. Al activarlo, una entidad compatible puede representar un grupo lógico; las recompensas se multiplican por el tamaño del grupo. Se excluyen jefes, mobs con estado personalizado, domesticados, heridos, con equipo, objetivo, pasajeros o etiquetas/PDC de otros plugins.

```yaml
mob-stacking:
  merge-radius: 4.0
  max-stack-size: 64
  batch-size: 64
  allowed-spawn-reasons:
    - NATURAL
    - SPAWNER
  disabled-worlds: []
  disabled-entities:
    - VILLAGER
    - IRON_GOLEM
    - SNOW_GOLEM
    - WARDEN
    - WITHER
    - ENDER_DRAGON
  multiply-drops: true
  multiply-experience: true
```

- Actívalo desde el panel de módulos o cambia `modules.mob-stacking` a `true`.
- Solo se fusionan nuevas apariciones permitidas automáticamente. Para procesar mobs de chunks ya cargados, un administrador puede usar `/sourcecore stacker scan`; el escaneo es manual, acotado y nunca fuerza cargas.
- `/sourcecore stacker stats` muestra fusiones, criaturas absorbidas, cola y rechazos de elegibilidad.
- La recuperación de recompensas permanece activa aunque el módulo se desactive, para conservar los drops/XP de stacks que ya existen.
- El tamaño máximo está limitado a 256. La cola y el escaneo se procesan por lotes para limitar el trabajo por tick.

### ItemStacking

```yaml
item-stacking:
  radius: 3.0
  max-amount: 0
  min-age-ticks: 0
  recheck-delay-ticks: 20
  whitelist: []
  blacklist: []
  disabled-worlds: []
```

Los objetos deben ser compatibles para fusionarse; no se fusionan objetos especiales o con metadatos/estados incompatibles. `max-amount: 0` utiliza el máximo propio del objeto. Una whitelist no vacía restringe la fusión a esos materiales.

### RedstoneLimiter

```yaml
redstone-limiter:
  mode: ALERT
  window-ticks: 20
  piston-max-moved-blocks: 0
```

- `ALERT`: registra/avisa, no cancela activaciones por superar el umbral.
- `LIMIT`: puede cancelar activaciones que superen el umbral.
- `window-ticks`: duración de la ventana de medición.
- `piston-max-moved-blocks: 0`: no añade un límite adicional de bloques movidos.

Empieza siempre con `ALERT`. Comprueba si los avisos corresponden a mecanismos legítimos antes de activar `LIMIT`.

Las regiones 3D se definen con coordenadas inclusivas y límites por mecanismo. Ejemplo de estructura:

```yaml
regions:
  spawn:
    world: world
    bounds:
      min-x: -100
      min-y: 0
      min-z: -100
      max-x: 100
      max-y: 320
      max-z: 100
    mechanisms:
      PISTON:
        per-block: 20
        per-chunk: 200
```

Las regiones tienen un máximo configurado de 128. Sus límites se suman a los límites globales; no asumas que una región reemplaza los globales.

### BlockLimiter — precaución especial

Está **desactivado por defecto**. Sus comprobaciones pueden tomar snapshots síncronos de chunks cargados cuando la caché no tiene el dato. Un radio de área 1, 2 o 3 puede inspeccionar hasta 9, 25 o 49 chunks cargados respectivamente.

Ejemplo de límite por chunk:

```yaml
block-limiter:
  per-chunk:
    HOPPER: 100
    CHEST: 200
  per-area:
    radius-chunks: 0
    limits: {}
  worlds: {}
  disabled-worlds: []
```

Mantén `radius-chunks: 0` si no necesitas límites por área. Prueba en un mundo controlado, mide MSPT y no habilites esta función de golpe en todos los mundos.

Un override de mundo con valor `0` desactiva el límite global por chunk de ese material en ese mundo. El límite por área, si está activo, sigue siendo independiente.

## 8. storage.yml

```yaml
sqlite:
  file: data.db
  wal: true
  busy-timeout-ms: 5000
```

La base de datos vive dentro de `plugins/SourceCore/`. No pongas rutas fuera de esa carpeta ni conviertas el archivo o sus directorios en enlaces simbólicos a otra ubicación. Cambiar este archivo requiere reiniciar el servidor.

No elimines `data.db` para restablecer configuraciones: contiene datos persistentes de jugadores y preferencias.

## 9. menus.yml

Este archivo cambia la presentación de los menús, no la lógica del plugin ni crea funciones nuevas.

Ejemplo:

```yaml
menus:
  tools:
    rows: 4
    filler: false
    decorations:
      - slot: 0
        material: BLACK_STAINED_GLASS_PANE
    items:
      tools-cleanup:
        slot: 10
        material: SPONGE
        visible: true
        glow: false
        lang: gui.tools.cleanup
```

- `rows`: filas del inventario, normalmente de 1 a 6.
- `filler`: relleno automático; puede ser `false`, `true` o un material.
- `decorations`: elementos decorativos en huecos libres.
- `slot`: posición del elemento.
- `material`: material de Minecraft.
- `visible`: muestra u oculta el elemento.
- `glow`: brillo visual.
- `lang`: clave de texto en el archivo de idioma.

Los textos están en `lang/`, no en `menus.yml`. No puedes crear acciones nuevas ni cambiar qué hace un botón desde este archivo. Los menús paginados conservan su tamaño de seis filas.

## 10. Cambios recomendados para una primera instalación

Para un servidor general:
1. Completa el asistente con **General-purpose**.
2. Mantén `block-limiter` apagado.
3. Mantén RedstoneLimiter en `ALERT`.
4. Conserva los umbrales iniciales de protección.
5. No cambies SQLite hasta tener una razón operativa.
6. Haz una copia de seguridad antes de cada lote de cambios.
7. Cambia una sola familia de ajustes y verifica el resultado.

No existe una configuración universal óptima: población, granjas, plugins, hardware y estilo de juego cambian el resultado.

### Auction house

`economy.yml` also controls the escrow-backed auction bidding policy:

```yaml
auction-house:
  min-bid-increment-percent: "5"
  anti-snipe:
    window-seconds: 120
    extend-seconds: 120
    max-extensions: 10
```

The minimum increment is applied to the current bid and rounded up to the currency's smallest unit. Anti-sniping extends an auction only while it is inside the configured window and has not reached the extension cap. These settings reload with the auction module. Buy-now, listing creation, cancellation and expiry settlement remain disabled until their item/funds recovery workflows are implemented.




### Server market

The optional server market module is enabled by default. Create a market and add material-based products:

```text
/market create <id> <name> <currency>
/market product add <marketId> <MATERIAL> <buyPrice> <stock|-1> <name...>
/market product remove <productId>
/market [marketId]
/market buy <productId> <quantity> [operationId]
```

A stock value of `-1` means unlimited stock. Purchases validate market hours/days, permissions, stock/restock and per-player limits. The ledger transfer, SALES tax, stock decrement, purchase receipt and mailbox item delivery are committed in one SQLite transaction. Sales tax combines the market's configured percentage with progressive SALES brackets; exemptions are respected.

Current scope is safe material-based buying. The module does not yet implement selling items back to markets, player-owned shop payouts, rotations, or safe conversion of legacy Java-serialized custom item payloads. Products with unsupported legacy custom item data fail closed without charging the buyer.



### Traders

Open traders with `/trader` or `/trader <id>`. Admins can create traders and money-only offers:

```text
/trader create <id> <name> [permission]
/trader bind <npcKey> <traderId>
/trader unbind <npcKey>
/trader offer add <traderId> <cost> <costCurrency|-> <reward> <rewardCurrency|-> <maxUses> <globalStock|-1> <cooldownSeconds>
/trader offer enable <offerId>
/trader offer disable <offerId>
/trader enable <id>
/trader disable <id>
```

Money-only trades atomically apply cost debit, reward payout, global stock, per-player use/cooldown state and a durable operation receipt. Player rewards are net of INCOME tax. Offers requiring items or command execution are deliberately unavailable until they have a safe inventory journal and command allowlist; imported offers with those payloads fail closed.

### Player-owned shops

The player-shop browser is available with `/pshop`; open a shop with `/pshop <shopId>`. Purchase a listing with `/pshop buy <listingId> <quantity> [operationId]`. Create a listing with `/pshop list <price> [currency]`; this publishes the entire stack currently held in the main hand and automatically creates an open shop if the player has none. The shop uses one currency while open.

Listing creation tags the held stack with a persistent operation token, writes a PREPARED journal, locks inventory movement during the handoff, removes the tagged stack, then atomically creates the listing and completes the journal. Interrupted operations are reconciled on the owner's next join; orphan tokens are stripped without deleting the item.

Purchases are atomic: buyer payment, SALES tax, seller INCOME withholding, stock/sold counters, purchase receipt and mailbox item delivery commit together. The buyer pays subtotal plus SALES tax; the seller receives subtotal minus INCOME tax; Treasury receives both taxes. Unsupported legacy Java-serialized item payloads fail closed without charging either party.

### Progressive and wealth taxes

The optional wealth-tax scheduler is disabled by default. Configure it in `economy.yml`:

```yaml
taxes:
  wealth:
    enabled: false
    currency: coins
    interval-hours: 24
    minimum-balance: "10000"
    batch-size: 100
```

Tax brackets are marginal/progressive and stored in SQLite. Use `/treasury tax set <SALES|INCOME|TRANSFER|WEALTH> <currency|*> <minimum> <ratePercent>` to add a bracket; `/treasury tax brackets <kind> <currency>` lists matching exact and wildcard brackets. Use `/treasury tax exempt <uuid|*> <kind|*> <note>` and `/treasury tax unexempt <id>` to manage exemptions. `/treasury tax calculate <player> <kind> <currency>` previews a player's estimated tax.

TRANSFER tax is applied automatically to direct player-to-player ledger transfers; the sender pays the transfer amount plus the computed tax, the recipient receives the full transfer amount, and the tax is credited to Treasury in the same transaction. INCOME tax is withheld from direct deposits and non-player-to-player payouts/escrow settlements into player accounts; the requested amount is treated as gross, the player receives net, and Treasury retains the tax. SALES tax is applied to server-market purchases. UUID/global exemptions are respected. Other domain-specific transaction paths are not implicitly taxed unless they use the tax-aware ledger hook.

Wealth tax assessments are UUID-based, bounded per scheduler pass, and recorded with the ledger transfer in one SQLite transaction. A successful assessment cannot be charged twice for the same interval. Configure brackets before enabling the scheduler.

### Virtual minions

`minions.yml` configura trabajadores virtuales persistidos en SQLite. No generan entidades, no fuerzan cargas de chunks y no simulan actividad del mundo mientras el servidor está apagado.

```yaml
limits:
  per-player: 5
production:
  interval-seconds: 300
  amount-per-cycle: 1
  max-catchup-cycles: 288
  max-cycles-per-pass: 4
costs:
  currency: coins
  miner: "1000"
  farmer: "1500"
  lumberjack: "2000"
  fisher: "2500"
upgrades:
  max-level: 5
  base-cost: "500"
  cost-multiplier: "2"
storage:
  base-capacity: 576
  per-level-increase: 288
fuel:
  enabled: false
  currency: coins
  cost-per-hour: "25"
  max-hours-per-refuel: 168
```

- Miner produce adoquín y farmer produce trigo en un almacén virtual con capacidad limitada.
- `/minion collect <id>` mueve el contenido al buzón compartido; la operación queda registrada y se recupera sin duplicar entregas tras un reinicio.
- Los ciclos usan un próximo vencimiento persistido, independiente de la hora de creación; pausar/reanudar no acumula producción durante la pausa.
- Cada mejora aumenta la producción, reduce el intervalo y amplía el almacenamiento. El pago y la aplicación de la mejora tienen un journal durable e idempotente.
- El combustible virtual es opcional y está desactivado por defecto. Al activarlo, /minion refuel <id> <hours> compra horas mediante el ledger compartido; el vencimiento y el pago tienen recuperación idempotente. Los ciclos sin combustible avanzan sin producir ni acumular backlog.
- La compra se reserva en escrow y solo se liquida al tesoro después de guardar el minion. Fallos interrumpidos se recuperan automáticamente.
- La producción es virtual: no mina bloques ni cosecha cultivos del mundo. Los límites de almacenamiento y recuperación no implican que el mundo o sus chunks deban cargarse.

## warps.yml

- `homes.default-limit`: default personal-home cap (1–1000); permission `sourcecore.warp.home.limit.<n>` raises the player's cap to the highest granted tier, while `sourcecore.warp.home.unlimited` grants the safety ceiling.
- `homes.name-max-length`: maximum home name length; names accept Unicode letters/numbers, underscore and hyphen.
- `homes.denied-worlds`: worlds where new homes cannot be created.
- `homes.teleport.safe-search-radius`: bounded search radius for a safe feet/head/floor position.
- `homes.teleport.allow-cross-world`: whether saved homes may teleport across worlds.
- `spawn.group-priority`: ordered permission-group spawn keys; players with `sourcecore.warp.spawn.group.<group>` use the first matching group, then current-world spawn, global spawn, and the world's native spawn.
- On Paper, unloaded destination chunks are loaded asynchronously. On Spigot, unloaded chunks are refused rather than synchronously loaded on the server thread.

- Spawn points can be set with `/setspawn` (current world), `/setspawn global`, or `/setspawn group:<name>`. Group selection uses `spawn.group-priority` and `sourcecore.warp.spawn.group.<name>`.

## TPA configuration

- `tpa.expiry-seconds`: pending request lifetime (10–300 seconds).
- `tpa.cooldown-seconds`: minimum delay between outgoing requests (0–3600 seconds).
- `tpa.max-pending`: global pending request cap (1–2000).
- Permissions: `sourcecore.warp.tpa.use`, `sourcecore.warp.tpa.accept`, and optional `sourcecore.warp.tpa.ignore`.

## Cosmetics — cosmetics.yml

The shared cosmetics catalog is configured in `cosmetics.yml`. Set the shared economy currency with `currency`, choose whether purchases equip automatically with `auto-equip-after-purchase`, then define entries under `catalog.<type>.<id>`.

Each item supports:
- `display`: player-facing item name (MiniMessage).
- `value`: prefix/tag/message/title value (MiniMessage except chat color, which uses bounded legacy codes such as `&a`).
- `subtitle`: optional join-title subtitle.
- `price`: non-negative decimal amount in the selected currency.
- `icon`: Bukkit item material.
- `permission`: optional permission required to see and use the item.
- `enabled`: whether it is available in the catalog.

The importer may add missing supported catalog entries from SourceCosmetics/SourceChat. Review the generated backup before manually deleting imported entries.

Cosmetic effect controls are also in `cosmetics.yml`:
- `effects.particles.enabled`: enable/disable ambient player particles.
- `effects.particles.count-per-player`: bounded particle count per player update (1-24).
- `effects.arrow-trails.enabled`: enable/disable projectile trails.
- `effects.arrow-trails.max-tracked-projectiles`: cap tracked arrows (1-4096).

Particle and arrow-trail item values must be Bukkit particle enum names that do not require extra particle data. Invalid or unsupported values are ignored. The shared effect task runs on the server thread at a fixed interval; it does not create one task per player/projectile and never loads chunks.

## Optional LuckPerms administration

- Install LuckPerms 5.x to activate the SourceCore `/permissions` group/rank management command and searchable GUI.
- SourceCore treats LuckPerms as an optional soft dependency. Without it, the rest of SourceCore continues normally and permission administration reports that the provider is unavailable.
- Grant staff the `sourcecore.admin.permissions` permission (operator by default). The GUI supports group creation, permission-node add/remove/allow/deny, and assigning/removing a group from an online player; commands also support user group add/remove/list.
- SourceCore does not store a second copy of LuckPerms groups or permissions. LuckPerms remains the source of truth. The GUI edits global permission nodes only; context-scoped and temporary nodes are left untouched; the GUI edits only permanent global nodes.

## Native moderation

- The punishments module is enabled by default and persists UUID-based ban, temporary ban, mute, temporary mute, warning and kick records in SourceCore's shared database.
- Commands: /punish ban, tempban, mute, tempmute, warn, kick, history, gui, pardon; /punish unban and /punish unmute revoke active records. The searchable /punish gui <player> view is read-only. Grant staff sourcecore.admin.punishments (included under sourcecore.admin).
- Temporary sanctions expire from their stored timestamp. When the database is unavailable during join-state verification, chat remains blocked and the module retries instead of silently treating the player as unpunished.
- This is SourceCore's native moderation store. It is not synchronized with LiteBans, AdvancedBan or LibertyBans yet; do not run parallel punishment systems without choosing one source of truth.
