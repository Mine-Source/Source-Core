# 📖 SourceCore — Guía completa para principiantes

Esta guía explica **qué hace cada parte de SourceCore, cómo se usa y cómo se configura**, paso a paso y sin dar
nada por sabido. Si nunca has configurado un plugin, empieza por el capítulo 1 y sigue en orden.

> **Aviso honesto:** La release base publicada es **v1.0.7**; la rama de preproducción prepara **v1.0.8**. GitHub Actions compila con Java 21, valida YAML y traducciones ES/EN, verifica los artefactos (incluidas las bibliotecas SQLite nativas Linux ARM64/x86_64) y arranca un servidor Paper 1.21.11 temporal para ejecutar smoke checks de consola en x86_64. El arranque nativo ARM64 sigue pendiente de validación en el host objetivo. No hay suite JUnit/Surefire ni pruebas automatizadas con jugadores o benchmarks: el smoke test confirma que el plugin arranca y responde a comandos de consola, pero **no sustituye la aceptación funcional en un servidor real con jugadores**. Instala primero en un servidor de pruebas y sigue la lista de verificación. Plan detallado: [PREPRODUCTION-TEST-PLAN.md](PREPRODUCTION-TEST-PLAN.md). Último smoke test Paper 1.21.11 aprobado: [GitHub Actions #513](https://github.com/Mine-Source/Source-Core/actions/runs/47773790741). English version: [README.en.md](README.en.md).

---

## Índice

1. [Qué es SourceCore](#1-qué-es-sourcecore)
2. [Instalación](#2-instalación)
3. [Primer arranque y el asistente de configuración](#3-primer-arranque-y-el-asistente-de-configuración)
4. [Cómo se configura (GUI y archivos)](#4-cómo-se-configura-gui-y-archivos)
5. [Los módulos](#5-los-módulos)
6. [Utilidades de jugador](#6-utilidades-de-jugador-player-utilities)
7. [Información de jugadores](#7-información-de-jugadores-player-info)
8. [Preferencias personales](#8-preferencias-personales-preferences)
9. [Sistema AFK](#9-sistema-afk)
10. [Sentarse (interactions)](#10-sentarse-interactions)
11. [Utilidades de servidor y guía](#11-utilidades-de-servidor-y-guía)
12. [Rendimiento (SourcePerformance)](#12-rendimiento-sourceperformance)
13. [Limitadores](#13-limitadores-entidades-ítems-redstone-bloques)
14. [Limpieza segura](#14-limpieza-segura)
15. [Protección](#15-protección)
16. [Idiomas y editor de traducciones](#16-idiomas-y-editor-de-traducciones)
17. [Copias de seguridad y restauración](#17-copias-de-seguridad-y-restauración)
18. [Comando /sourcecore completo](#18-comando-sourcecore-completo)
19. [Permisos](#19-permisos)
20. [PlaceholderAPI](#20-placeholderapi)
21. [Para desarrolladores: API y eventos](#21-para-desarrolladores-api-y-eventos)
22. [Base de datos](#22-base-de-datos)
23. [Recetas: configuraciones listas para copiar](#23-recetas-configuraciones-listas-para-copiar)
24. [Solución de problemas y preguntas frecuentes](#24-solución-de-problemas-y-preguntas-frecuentes)
25. [Compatibilidad, limitaciones y compilación](#25-compatibilidad-limitaciones-y-compilación)
26. [Glosario](#26-glosario)

---

## 1. Qué es SourceCore

SourceCore es un plugin para servidores **Paper 1.21.11** que agrupa en uno solo muchas funciones que normalmente
requieren varios plugins:

- **Comodidades para jugadores:** mesas de crafteo virtuales, curarse, volar, sombrero, etc.
- **Información:** ping, tiempo de juego, última conexión, jugadores cercanos.
- **Preferencias personales:** hora y clima solo para ti, idioma propio, sonidos…
- **AFK** automático, **sentarse** en escaleras.
- **Herramientas de servidor:** `/serverinfo`, `/world`, `/rules`, `/help`, `/guide`.
- **SourcePerformance:** vigila el rendimiento, encuentra acumulaciones de entidades, aconseja ajustes y limita
  entidades, ítems, redstone y bloques.
- **Protecciones básicas** (límites de velocidad de acciones, perlas de ender, ítems anómalos).

Ideas clave que conviene entender desde el principio:

| Concepto | Qué significa |
|---|---|
| **Módulo** | Cada gran función es un módulo independiente. Puedes encender o apagar los que quieras. Un módulo apagado no consume nada y sus comandos desaparecen. |
| **GUI** | Menús dentro del juego (con cofres/inventarios). Es la forma **recomendada** de configurar: valida lo que escribes y crea copias de seguridad. |
| **Perfil** | Un conjunto de ajustes recomendados según el tipo de servidor (Survival, SkyBlock…). |
| **Idioma** | Español (`es_ES`, por defecto) e inglés (`en_US`). Cada jugador puede elegir el suyo. |

> **SourceCore no es un anticheat.** Su sección de protección solo limita ráfagas de acciones y casos concretos;
> no detecta hacks de movimiento, combate, etc.

---

## 2. Instalación

**Requisitos**

- Servidor **Paper 1.21.11**. **SourceCore es solo para Paper**: usa APIs propias de Paper (por ejemplo
  `EntityAddToWorldEvent`) y no funciona en Spigot ni en Bukkit puro.
- **Java 21**.
- *Opcionales:* **PlaceholderAPI** (para usar datos de SourceCore en otros plugins) y **Spark** (si está instalado,
  SourceCore lo detecta, lo recomienda para perfilar y no duplica su trabajo).
- No necesita instalar ninguna base de datos: el driver de **SQLite va incluido dentro del JAR**.

**Pasos**

1. Descarga `SourceCore-x.x.x.jar` (sección *Releases* del repositorio).
2. Cópialo a la carpeta `plugins/` de tu servidor.
3. Inicia (o reinicia) el servidor. **No uses `/reload`**: reinicia siempre.
4. Comprueba la consola: debe indicar que SourceCore se activó sin errores.

Al arrancar se crea la carpeta `plugins/SourceCore/` con:

```
plugins/SourceCore/
├── config.yml          ← ajustes generales, AFK, sentarse, protección
├── modules.yml         ← qué módulos están encendidos
├── menus.yml           ← diseño de la guía (/guide)
├── performance.yml     ← monitor, alertas, analizadores, limpieza, optimización
├── limits.yml          ← límites de entidades, ítems, redstone y bloques
├── storage.yml         ← ajustes de la base de datos
├── data.db             ← base de datos SQLite (jugadores, preferencias, alertas)
├── lang/
│   ├── es_ES.yml       ← textos en español
│   └── en_US.yml       ← textos en inglés
└── backups/            ← copias de seguridad automáticas de tus configuraciones
```

---

## 3. Primer arranque y el asistente de configuración

Mientras no completes el asistente, los administradores (con permiso) reciben un **aviso clicable** al entrar.

Ejecuta:

```
/sourcecore setup
```

Se abre un menú de **7 pasos**. **No se escribe nada en tus archivos hasta pulsar *Finalizar* en el último
paso**, así que puedes cancelar sin riesgo.

| Paso | Qué eliges | Consejo |
|---|---|---|
| 1. Idioma | Idioma predeterminado del servidor. | Los jugadores pueden cambiar el suyo después con `/language`. |
| 2. Tipo de servidor | Perfil: **Survival, SkyBlock, Factions, Creative, Minigames, General-purpose**. | Elige el más parecido; es el paso más importante. Si dudas: *General-purpose*. |
| 3. Módulos | Enciende/apaga módulos. | Se puede cambiar en cualquier momento. |
| 4. Perfil de rendimiento | Intensidad de los límites: **Estricto** (×0,7), **Equilibrado** (×1,0), **Permisivo** (×1,5). | *Equilibrado* es un buen inicio. Estricto = límites más bajos. |
| 5. Protecciones | Límites de velocidad de acciones, perlas de ender, ítems enormes. | Déjalas activadas salvo motivo concreto. |
| 6. Personalización | Sonidos, barra de acción, guía para jugadores nuevos, etc. | Gusto personal. |
| 7. Resumen | Revisas todo y pulsas **Finalizar**. | Aquí se guardan los cambios. |

### ¿Qué cambia cada perfil?

Cada perfil fija límites de entidades por chunk, límites de bloques, el modo de redstone y qué módulos se
encienden:

| Perfil | Entidades por chunk (hostiles / animales / agua / ambientales) | Bloques limitados | Redstone | Perlas (cooldown) | Módulos distintos |
|---|---|---|---|---|---|
| **Survival** | 80 / 60 / 40 / 20 | — | ALERT | 0 s | — |
| **SkyBlock** | 40 / 40 / 20 / 10 (+ aldeanos 40) | Tolvas 40, cofres 100, pistones 50, cactus 100 | ALERT | 0 s | activa `block-limiter` |
| **Factions** | 60 / 40 / 30 / 15 | Tolvas 60, cofres 150, pistones 60 | ALERT | 10 s | activa `block-limiter` y `redstone-limiter` |
| **Creative** | 120 / 100 / 60 / 30 (+ aldeanos 100) | — | ALERT | 0 s | — |
| **Minigames** | 100 / 80 / 50 / 25 | — | ALERT | 0 s | **apaga** `afk`, `guide`, `entity-limiter`, `item-stacking`, `redstone-limiter`, `block-limiter` |
| **General-purpose** | 80 / 80 / 40 / 20 | Tolvas 100, cofres 200, pistones 100, cactus 200 | ALERT | 0 s | — |

Todos los perfiles dejan el limitador de redstone en **ALERT** (solo avisa). Pasar a `LIMIT` es una decisión tuya.
Estos límites de entidades solo actúan sobre apariciones **naturales** (ver [limitador de entidades](#131-limitador-de-entidades-entity-limiter)).

> La **intensidad** multiplica los números anteriores. Ejemplo: 60 hostiles con *Estricto* → 42; con *Permisivo* → 90.

Puedes repetir el asistente cuando quieras con `/sourcecore setup`.

---

## 4. Cómo se configura (GUI y archivos)

### 4.1 La forma fácil: la GUI

```
/sourcecore settings
```

(o `/sourcecore` sin argumentos para el panel principal). Desde ahí accedes a:

- **Módulos:** enciende/apaga cada módulo con un clic.
- **Ajustes por categoría** (14 categorías, 94 ajustes): General, Jugadores, AFK, Interacciones, Preferencias,
  Rendimiento, Entidades, Objetos, Redstone, Bloques, Limpieza, Protección, Idiomas y Almacenamiento. Cada ajuste
  muestra **su explicación**, su valor actual, su valor por defecto y sus límites permitidos.
- **Presets:** aplica de golpe un perfil recomendado.
- **Copias de seguridad:** restaura la copia más reciente de cualquier archivo de configuración.
- **Editores de límites** (Herramientas): límites de entidades por categoría, por tipo, por radio y por mundo;
  límites de bloques y de mecanismos de redstone.
- **Listas** (mundos, materiales, tipos de entidad, motivos de aparición…): botón para añadir con un selector y
  clic derecho para quitar.
- **Idiomas:** gestor de idiomas y editor de traducciones.

**Cómo editar un ajuste**

- *Interruptores (sí/no):* un clic los cambia.
- *Números:* clic izquierdo = sube un paso, clic derecho = baja un paso, **Mayús + clic izquierdo** = escribir el
  valor en el chat (`cancelar` o `cancel` para abortar), **Mayús + clic derecho** = restablecer el valor por defecto.
- *Opciones (como `ALERT`/`LIMIT`):* cada clic pasa a la siguiente.

**Cambios pendientes:** al modificar ajustes, estos quedan *pendientes* hasta que los **apliques/guardes**. Antes
de guardar, SourceCore **valida** los valores (rangos, tipos) y crea una **copia de seguridad** automática. Si algo
sale mal puedes **restaurar el archivo** o **volver a los valores por defecto**.

Algunos ajustes (los de almacenamiento/SQLite y la sustitución de comandos integrados) están marcados como
**requieren reinicio**. Los cambios del editor de límites se aplican al instante.

### 4.4 Personalizar los menús (`menus.yml`)

Todos los menús se pueden personalizar sin tocar el código. Los **textos nunca se escriben en `menus.yml`**: se usan
claves de idioma (`lang/*.yml`), así que siguen funcionando con cualquier idioma.

Menús personalizables (`menus.<id>`): `dashboard`, `settings`, `settingscategory`, `modules`, `performance`,
`diagnose`, `entities`, `chunks`, `optimize`, `protection`, `alerts`, `cleanup`, `tools`, `presets`, `backups`,
`serverinfo`, `limitseditor`, `languagemanager`, `languagedetail`, `translationcategory`, `translationkeys`,
`wizard` (asistente inicial), `preferences`, `guide`, `confirm` y `selector`.

```yaml
menus:
  tools:
    rows: 4                       # filas (1-6; los menús paginados siempre tienen 6)
    title: gui.tools.title        # clave de idioma de otro título (opcional)
    filler: false                 # false = sin relleno | true | MATERIAL (por defecto, style.filler)
    decorations:                  # elementos decorativos en huecos libres
      - {slot: 0, material: BLACK_STAINED_GLASS_PANE}
    items:
      tools-cleanup:              # = clave de idioma gui.tools.cleanup sin "gui." y con guiones
        slot: 10                  # posición
        material: SPONGE          # material
        visible: true             # false = oculto (no se muestra ni se puede pulsar)
        glow: false               # brillo
        lang: gui.tools.cleanup   # otra clave de idioma base (<lang>.name y <lang>.lore)
```

- El **orden** de los elementos se controla con su `slot`.
- Los botones de navegación comunes (`common-back`, `common-close`, `common-prev`, `common-next`, `common-page`)
  se personalizan igual dentro de cada menú.
- Cada menú ya trae sus valores por defecto escritos en `menus.yml`; edita solo lo que quieras cambiar y ejecuta
  `/sourcecore reload`.
- Un valor inválido (material desconocido, clave de idioma inexistente) se ignora y se usa el valor por defecto.

**Qué puede cambiar `menus.yml` (y qué no):**

- Por menú: **filas** (1-6), **título** (otra clave de idioma), **relleno** y **decoraciones**. Los menús paginados
  (selectores, listas, chunks, idiomas...) tienen siempre 6 filas.
- Por elemento: **slot, material, visibilidad, brillo y clave de idioma**. También los elementos dinámicos: módulos
  (`module-<id>`), perfiles (`profile-<id>`), idiomas (`language-<código>`), indicadores de rendimiento (`tps`, `mspt`,
  `memory`, `gc`, `cpu`...), ajustes (`setting-<id>`), páginas de la guía (`page-<id>`), etc. Un grupo
  (`module`, `profile`, `language`, `entry`, `setting`...) cambia material, brillo, visibilidad o idioma de todos a la vez.
- El **slot** solo se aplica a elementos con identificador propio y fijo; en las listas y cuadrículas dinámicas
  (entradas de lista, un icono por mundo...) lo decide el menú. Un slot fuera del inventario oculta el elemento.
- El orden de dibujo es: botones, **decoraciones** (solo en huecos libres) y **relleno** (lo que siga libre).
  Con `filler: false` no se rellena nada.
- **No** cambia los textos (están en `lang/`), **no** cambia lo que hace cada botón y **no** crea botones nuevos.
  Tampoco es un editor dentro de Minecraft: se edita el archivo y se ejecuta `/sourcecore reload`.

### 4.2 La forma manual: editar archivos

1. Abre el archivo en `plugins/SourceCore/` con un editor de texto (Bloc de notas++, VS Code…).
2. Respeta la **sangría con espacios** (nunca tabuladores). YAML es estricto con esto.
3. Guarda y ejecuta `/sourcecore reload` (o reinicia).
4. Si el archivo tiene un error de formato, SourceCore lo avisa en consola; corrige el error o restaura una copia
   desde la GUI.

> **Truco para no equivocarte:** antes de tocar un archivo a mano, haz tu propia copia. Aun así SourceCore guarda
> copias automáticas cuando guardas desde la GUI (por defecto conserva las **10** últimas por archivo;
> `backups.keep` en `config.yml`, rango 1–100).

### 4.3 Recargar

```
/sourcecore reload
```

Relee todos los archivos y reinicia los módulos activos. Los cambios de `storage.yml`
**necesitan reinicio completo**.

---

## 5. Los módulos

Se controlan en `modules.yml`, con `/sourcecore modules` o en la GUI.

```
/sourcecore modules list                  ← ver estado
/sourcecore modules enable  <id>          ← encender
/sourcecore modules disable <id>          ← apagar
```

| Id del módulo | Para qué sirve | Por defecto |
|---|---|---|
| `player-utilities` | Mesas virtuales, `/heal`, `/fly`, `/god`… | ✅ |
| `player-info` | `/ping`, `/seen`, `/playtime`, `/near`, `/whois`… | ✅ |
| `preferences` | `/ptime`, `/pweather`, `/preferences`, `/language` | ✅ |
| `afk` | Estado AFK automático y `/afk` | ✅ |
| `interactions` | Sentarse en escaleras/losas | ✅ |
| `server-utilities` | `/serverinfo`, `/world`, `/rules`, `/help` | ✅ |
| `guide` | `/guide` y guía para nuevos | ✅ |
| `performance` | Monitor, alertas, analizadores, optimización | ✅ |
| `entity-limiter` | Límite de entidades por chunk | ✅ |
| `item-stacking` | Une ítems del suelo | ✅ |
| `redstone-limiter` | Controla relojes/máquinas de redstone abusivas | ✅ |
| `block-limiter` | Límite de bloques por chunk | ❌ |
| `cleanup` | Limpieza segura de ítems y mobs | ✅ |
| `protection` | Límites de acciones, perlas, ítems anómalos | ✅ |

**Al apagar un módulo** se liberan sus comandos, eventos y tareas: no sigue gastando recursos. Si un comando
desaparece, lo primero que debes revisar es si su módulo está encendido.

---

## 6. Utilidades de jugador (`player-utilities`)

### Mesas virtuales
Abren la interfaz sin necesidad del bloque.

| Comando | Qué abre |
|---|---|
| `/craft` | Mesa de crafteo |
| `/anvil` | Yunque |
| `/grindstone` | Piedra de afilar |
| `/loom` | Telar |
| `/stonecutter` | Cortapiedras |
| `/cartography` | Mesa de cartografía |
| `/smithing` | Mesa de herrería |
| `/enchanting` | Mesa de encantamientos |
| `/enderchest [jugador]` | Cofre de ender (el tuyo o el de otro, con permiso) |
| `/dispose` | Cubo de basura: **lo que dejes dentro se destruye** al cerrar |

### Cuerpo y objetos

| Comando | Qué hace |
|---|---|
| `/hat` | Pone en tu cabeza el objeto de tu mano |
| `/heal [jugador]` | Restaura la vida (y opcionalmente comida y efectos) |
| `/feed [jugador]` | Restaura el hambre |
| `/fly [jugador]` | Activa/desactiva el vuelo |
| `/speed <0-10> [fly\|walk] [jugador]` | Velocidad de vuelo o de caminar |
| `/god [jugador]` | Modo invulnerable |
| `/ext [jugador]` | Apaga el fuego |
| `/repair [hand\|all]` | Repara el objeto de la mano o todo el inventario (`all` requiere permiso extra) |
| `/more` | Rellena el objeto de la mano hasta la pila máxima |

### Configuración (`config.yml`)

```yaml
player-utilities:
  speed-max: 10            # velocidad máxima permitida en /speed (1–10)
  heal:
    restore-food: true     # /heal también llena el hambre
    extinguish: true       # /heal también apaga el fuego
    clear-negative-effects: true   # /heal quita efectos negativos
  feed:
    saturation: 5          # saturación que da /feed (0–20)
  repair:
    include-armor: true    # /repair all incluye armadura
```

> Aplicar estos comandos **a otros jugadores** requiere los permisos `.others` (ver [Permisos](#19-permisos)).

**Estados temporales:** el vuelo (`/fly`) y las velocidades (`/speed`) se guardan en los datos del jugador de
Minecraft, así que SourceCore los **restaura al desconectarse** y al apagar el módulo (el vuelo solo se retira en
Survival/Aventura; Creative y Spectator conservan el suyo), para que nadie vuelva a entrar con vuelo o velocidad
accidentales. El modo `/god` vive solo en memoria y se pierde al salir.

---

## 7. Información de jugadores (`player-info`)

| Comando | Qué muestra |
|---|---|
| `/ping [jugador]` | Latencia |
| `/seen <jugador>` | Cuándo se conectó por última vez |
| `/playtime [jugador]` | Tiempo de juego |
| `/near [radio]` | Jugadores cercanos |
| `/list` | Jugadores conectados |
| `/compass` | Hacia dónde miras |
| `/depth` | Tu altura respecto al nivel del mar |
| `/whois <jugador>` | Ficha de un jugador (la IP y la ubicación requieren permisos extra) |

```yaml
player-info:
  near:
    default-radius: 100   # radio si no indicas uno
    max-radius: 500       # radio máximo que se puede pedir
```

---

## 8. Preferencias personales (`preferences`)

Cada jugador tiene sus propios ajustes, guardados en la base de datos y aplicados al entrar.

```
/preferences       ← abre el menú de preferencias
```

| Comando | Qué hace |
|---|---|
| `/ptime <day\|noon\|night\|midnight\|ticks\|reset>` | Fija **la hora solo para ti** (nadie más lo ve). `reset` vuelve a la hora real del mundo |
| `/pweather <clear\|rain\|reset>` | Fija **el clima solo para ti** |
| `/language [código\|reset]` | Tu idioma personal (`es_ES`, `en_US`…) |

Horas con nombre de `/ptime`: `sunrise`, `day`, `noon`, `sunset`, `night`, `midnight`. También puedes poner
ticks (0–24000).

En el menú también puedes ajustar visibilidad, sonidos y notificaciones personales.

---

## 9. Sistema AFK

AFK significa *away from keyboard* (ausente). SourceCore lo detecta **comparando marcas de tiempo**, sin crear una
tarea por cada jugador, por lo que es muy ligero.

- Un jugador pasa a AFK cuando lleva **`timeout-seconds`** sin actividad.
- La actividad incluye movimiento, interacción, colocar/romper bloques, chat y comandos (y, si `detect-rotation`
  está activo, también girar la cámara).
- `/afk` lo activa o desactiva manualmente.
- Al entrar/salir de AFK se lanzan los eventos `AfkEnterEvent` y `AfkExitEvent` (para otros plugins).

```yaml
afk:
  timeout-seconds: 300        # 5 minutos sin actividad → AFK (30–86400)
  check-interval-seconds: 5   # cada cuánto revisa (1–60)
  broadcast: true             # avisa en el chat al entrar/salir
  exempt-creative: false      # true = los jugadores en creativo nunca pasan a AFK solos
  exempt-spectator: true      # true = lo mismo para espectadores
  exempt-vehicle: false       # true = lo mismo si van en un vehículo
  detect-rotation: true       # girar la cámara cuenta como actividad
  visual:
    tab-prefix: true          # prefijo visible en la lista de jugadores (TAB)
```

> **¿Un jugador no debe pasar nunca a AFK automáticamente?** Dale el permiso `sourcecore.afk.exempt`.

---

## 10. Sentarse (`interactions`)

Haz **clic derecho** sobre unas escaleras (y, si está activado, sobre losas) para sentarte. No hay comando.

```yaml
interactions:
  sit:
    require-sneak: false       # true = hay que agacharse para sentarse
    require-empty-hand: true   # true = solo si no llevas nada en la mano
    slabs: true                # permite sentarse en losas
    max-distance: 3.0          # distancia máxima al bloque
    y-offset: -0.35            # altura del asiento (-1.0 a 1.0)
    extra-materials: []        # otros bloques sólidos donde sentarse, p. ej. [STONE]
    disabled-worlds: []        # mundos donde no se puede sentar
```

Necesita el permiso `sourcecore.sit` (por defecto, todos).

Detalles de seguridad: cada asiento se identifica por **mundo + coordenadas** (dos mundos nunca comparten bloqueo),
se exige espacio libre de dos bloques sobre el asiento (sin sólidos ni líquidos) y el asiento (un armor stand
invisible **no persistente**, que nunca se guarda en disco) se elimina al bajar, desconectarse, morir,
teletransportarse, romperse el bloque o apagar el módulo/servidor, devolviendo al jugador a un suelo sólido cercano. La búsqueda de salida está limitada a 2 bloques y solo consulta chunks ya cargados; si no encuentra una posición segura local, no fuerza cargas ni teletransporta al jugador a la superficie.

---

## 11. Utilidades de servidor y guía

### Comandos (`server-utilities`)

| Comando | Qué hace |
|---|---|
| `/serverinfo` | Versión, jugadores, TPS y datos del servidor |
| `/world [mundo]` | Información de un mundo (la semilla requiere `sourcecore.world.seed`) |
| `/rules` | Muestra las reglas del servidor |
| `/help [comando\|página]` | Ayuda de **los comandos que tú puedes usar** |

> Por defecto (`commands.override-builtin: false`) SourceCore **no reemplaza** ningún comando existente (ni los de
> Paper/vanilla ni los de otros plugins). Si un nombre como `/help` o `/list` ya está ocupado, el de SourceCore
> sigue disponible como `/sourcecore:help`, `/sourcecore:list`… Si activas `override-builtin: true`, los comandos
> integrados del servidor con el mismo nombre se sustituyen mientras el módulo esté activo y se restauran al
> desactivarlo; los comandos de otros plugins nunca se tocan.

### La guía (`/guide`)

Abre un menú con páginas informativas para jugadores. Se muestra automáticamente a quien entra por primera vez
(`show-on-first-join: true` en `menus.yml`).

```yaml
guide:
  show-on-first-join: true
  pages:
    start:      { icon: COMPASS,            slot: 10, command: sourcecore:help }
    stations:   { icon: CRAFTING_TABLE,     slot: 12, command: sourcecore:craft }
    info:       { icon: SPYGLASS,           slot: 14, command: sourcecore:list }
    afk:        { icon: CLOCK,              slot: 16, command: sourcecore:afk }
    ...
```

Cada página tiene un **icono** (material), una **posición (slot)** y un **comando** que se ejecuta al hacer clic.
Los textos de cada página se editan en los idiomas (claves `guide.page.<id>.name`, `.summary`, `.lore`) con el
[editor de traducciones](#16-idiomas-y-editor-de-traducciones).

Las **reglas** (`/rules`) también son texto de idioma, editable desde el mismo editor.

---

## 12. Rendimiento (SourcePerformance)

Módulo `performance`. Es el corazón técnico del plugin.

### 12.1 Panel y monitor

```
/sourcecore performance
```

Muestra **TPS** (ticks por segundo; 20 es lo ideal), **MSPT** (milisegundos por tick; debe estar muy por debajo de
50), memoria, y tendencias recientes. El monitor toma una muestra cada `sample-interval-ticks`.

```yaml
monitor:
  sample-interval-ticks: 100   # 100 ticks = 5 segundos (20–1200)
  history-samples: 120         # muestras guardadas en memoria
```

> Si **Spark** está instalado, SourceCore lo detecta y **no duplica** su trabajo de perfilado.

### 12.2 Alertas

SourceCore avisa a los administradores (permiso `sourcecore.alerts`) cuando algo va mal. Las alertas usan la
**media de las últimas muestras**, nunca una sola (para evitar falsas alarmas por un tirón puntual).

```yaml
alerts:
  enabled: true
  window-samples: 3        # nº de muestras que se promedian
  tps-warn: 17.0           # aviso si el TPS medio baja de esto
  tps-critical: 12.0       # alerta crítica
  mspt-warn: 45.0          # aviso si el MSPT medio supera esto
  gc-warn-percent: 10.0    # aviso por tiempo excesivo del recolector de basura
  heap-warn-percent: 90.0  # aviso por memoria casi llena
  cooldown-seconds: 300    # mínimo entre dos alertas iguales (anti-spam)
  notify-staff: true       # avisar en el juego
  log-to-database: true    # guardar historial en la base de datos
```

Consultar historial: `/sourcecore alerts` (o menú *Alertas*). Otros plugins pueden escuchar
`PerformanceAlertEvent`.

### 12.3 Analizador de entidades y chunks

```
/sourcecore entities     ← entidades por mundo y categoría
/sourcecore chunks       ← zonas con más entidades (“hotspots”)
```

- Trabaja de forma **incremental** (poco a poco) y **nunca fuerza la carga de chunks**: solo mira lo que ya está
  cargado.
- Un chunk se marca como acumulación cuando supera `hotspot-min-entities`.
- Las alertas del monitor recalculan el ranking global de hotspots como máximo una vez por minuto; abrir `/sourcecore chunks` permite consultar el estado en ese momento.

```yaml
analyzer:
  hotspot-min-entities: 100     # entidades en un chunk para considerarlo acumulación
  chunks-per-player-warn: 900   # chunks cargados por jugador que ya son demasiados
  item-warn-count: 1000         # ítems sueltos que disparan aviso
```

### 12.4 Diagnóstico

```
/sourcecore diagnose
```

Revisa el estado del servidor y de SourceCore y te señala problemas probables, ordenados por importancia.

### 12.5 Asesor de optimización

Compara tu configuración con la recomendada para tu perfil y **propone cambios**; nunca cambia nada solo.

```
/sourcecore optimize list              ← ver recomendaciones
/sourcecore optimize apply <regla> ← preparar una regla concreta (queda pendiente 60 s)
/sourcecore optimize confirm           ← confirmar y aplicar
```

Cada recomendación explica **por qué**, **qué impacto tiene** y **qué cambia en el juego**. Antes de aplicar se
hace una **copia de seguridad** de los archivos afectados. Reglas disponibles:

| Regla | Qué ajusta |
|---|---|
| `view-distance` | Distancia de visión |
| `simulation-distance` | Distancia de simulación |
| `mob-spawn-range` | Rango de aparición de mobs |
| `spawn-monsters` / `spawn-ambient` | Límites de aparición de monstruos y ambientales |
| `tracking-animals` / `tracking-monsters` | Rango de seguimiento de entidades |
| `activation-animals` / `-monsters` / `-villagers` | Rango de activación (Spigot) |
| `hopper-check` | Frecuencia de comprobación de tolvas |
| `paper-max-collisions` | Colisiones entre entidades |
| `paper-optimize-explosions` | Cálculo de explosiones |
| `paper-redstone` | Implementación de redstone `ALTERNATE_CURRENT` |

SourceCore tampoco recomienda automáticamente `entities.spawning.per-player-mob-spawns`: cambia cómo se reparte el cupo de mobs entre jugadores, no garantiza una mejora de rendimiento y puede aumentar la población total. Elige ese comportamiento manualmente si buscas ese tipo de distribución.

SourceCore no modifica automáticamente `chunks.max-auto-save-chunks-per-tick`: Paper lo define como el máximo de chunks guardados por tick y no existe un valor universal que sea seguro recomendar sin medir el ritmo de guardado y la carga del servidor. Consulta la [documentación oficial de Paper](https://docs.papermc.io/paper/reference/world-configuration/).

SourceCore tampoco recomienda desactivar `hopper.disable-move-event`: Paper advierte que rompe plugins de protección y otros que dependen de `InventoryMoveItemEvent`.

Las distancias recomendadas por perfil se definen en `performance.yml`:

```yaml
optimization:
  profiles:
    survival:        { view-distance: 8,  simulation-distance: 6 }
    skyblock:        { view-distance: 6,  simulation-distance: 5 }
    factions:        { view-distance: 7,  simulation-distance: 5 }
    creative:        { view-distance: 10, simulation-distance: 8 }
    minigames:       { view-distance: 6,  simulation-distance: 5 }
    general-purpose: { view-distance: 8,  simulation-distance: 6 }
```

> Algunos cambios del servidor (archivos de Paper/Spigot) **requieren reiniciar** para surtir efecto. Revisa el
> aviso de cada recomendación; lee también el apartado *“qué cambia en el juego”* antes de confirmar.

---

## 13. Limitadores (entidades, ítems, redstone, bloques)

Todos se configuran en `limits.yml`. **Regla general: un valor `0` desactiva ese límite concreto.**
Editor en el juego: `/sourcecore` → **Herramientas**.

### 13.1 Limitador de entidades (`entity-limiter`)

Impide que se acumulen demasiadas criaturas en un chunk. Cuando se supera el límite, **se cancela la aparición de
la nueva criatura** (nunca mata ni elimina las existentes). Es deliberadamente conservador:

- Solo controla **criaturas vivas** (`HOSTILE`, `ANIMAL`, `VILLAGER`, `WATER`, `AMBIENT`, `OTHER_LIVING`), porque
  usa `CreatureSpawnEvent`. Ítems, orbes de experiencia, vehículos, proyectiles y armor stands **no se pueden
  limitar** con este mecanismo: solo se analizan (`/sourcecore entities`).
- Solo se limitan las apariciones con los motivos de `limited-spawn-reasons` (**por defecto solo `NATURAL`**).
  Spawners, crianza, huevos, comandos, golems, raids, etc. **no se tocan** salvo que los añadas tú.
- Los límites por defecto son altos (hostiles 80, animales 80, agua 40, ambientales 20, otros 80 por chunk).
- Los jefes (`Boss`) nunca se limitan.
- Los contadores solo incluyen entidades cargadas; SourceCore nunca fuerza carga de chunks. Los teleports entre mundos
  se validan si el chunk de destino ya está cargado; si no lo está, se omiten los límites locales de chunk/radio y
  solo se comprueba el límite del mundo.

```yaml
entity-limiter:
  per-chunk:
    categories:          # límite por categoría (0 o ausente = sin límite)
      HOSTILE: 80
      ANIMAL: 80
      WATER: 40
      AMBIENT: 20
      OTHER_LIVING: 80
    types: {}            # límite por tipo exacto (prioridad sobre la categoría), p. ej. VILLAGER: 30
# Si el nombre contiene ., %, o empieza por ~sc~, la clave usa ~sc~ + escapes (%2E para . y %25 para %).
  per-radius:
    radius: 32           # radio en bloques (0-512); ver "Cómo se cuenta el radio" abajo
    categories: {}
    types: {}
  per-world:
    default: {}          # límites por categoría aplicados al mundo entero
    worlds: {}           # límites distintos por nombre de mundo; 0 desactiva el límite heredado de esa categoría
    types: {}            # límites por tipo exacto y mundo; 0 desactiva el límite de categoría para ese tipo
  disabled-worlds: []    # mundos donde NO se aplica
  limited-spawn-reasons: # motivos de aparición que SÍ se limitan
    - NATURAL
  exempt-types: []       # tipos de entidad que nunca se limitan
```

Todo esto se edita desde la GUI: `/sourcecore` → **Herramientas** (por categoría, por tipo, por radio y por mundo,
incluidos límites por tipo exacto en un mundo) y categoría **Entidades** de los ajustes (motivos, tipos exentos, mundos). Cada vez que se bloquea una aparición se
genera una alerta (con tiempo de espera para no saturar al staff). Este limitador no tiene permiso de bypass porque
las apariciones no están ligadas a un jugador: usa `exempt-types` y `disabled-worlds`.

**Cómo se cuenta el radio:** el rastreador cuenta entidades **por chunk**, no por bloque. El chunk donde ocurre la
aparición siempre se incluye y también cualquier chunk vecino que **intersecte** el círculo. Es una aproximación
conservadora: puede contar entidades que estén fuera del radio exacto dentro de esos chunks y limitar alguna aparición
de más en los bordes, pero evita subestimar chunks cercanos y dejar pasar apariciones por una frontera. No es una
distancia exacta por entidad.

**Cómo se mantiene el recuento (y su retraso real):**

- El rastreador se alimenta de eventos de Paper (entrada/salida del mundo y teletransporte de entidades). Paper no
  tiene un evento de cambio de chunk, así que las entidades que **se mueven** entre chunks se reconcilian en lotes por
  tick (`analyzer.tracker-cycle-ticks`, 40 por defecto = unos 2 s): el recuento por chunk puede ir **con ese retraso**.
- El trabajo de cada tick tiene un **presupuesto de tiempo** (`analyzer.tracker-budget-micros`, 750 µs). Si el servidor
  tiene tantas entidades que no caben en el ciclo configurado, la vuelta real se alarga en lugar de saturar el tick (y
  se avisa una vez en la consola). Nunca escanea todo el servidor de golpe ni carga chunks.
- **Población inicial:** al activarse, las entidades ya cargadas se cuentan repartidas en varios ticks
  (`analyzer.tracker-populate-budget-micros`, 1000 µs; el presupuesto cuenta también las entidades dentro de cada chunk).
  Mientras dura, los comandos y menús de entidades avisan de que los datos están incompletos. El limitador
  **no aplica ningún límite de aparición hasta que termina la población inicial**: durante ese intervalo permite
  aparecer a las criaturas. Así evita escanear chunks de forma síncrona desde `CreatureSpawnEvent` y nunca consulta
  contadores incompletos. Otros plugins pueden comprobarlo con `entities().isTrackingComplete()` de la API.

#### Diagnóstico de tipos y navegación a hotspots

El comando `/sourcecore entities [mundo]` muestra categorías y hasta 10 tipos exactos más frecuentes por mundo. `/sourcecore chunks info [mundo] [x] [z]` muestra el desglose por categoría y tipo del chunk usando únicamente datos del tracker. En el menú de hotspots, clic abre el diagnóstico y Mayús + clic teletransporta únicamente si el chunk ya está cargado; nunca fuerza su carga.

#### Editor de límites y ItemStacking

Herramientas permite editar límites por categoría y tipo exacto, por mundo y por radio, además de BlockLimiter y RedstoneLimiter. El editor de ItemStacking administra radio, cantidad máxima, edad mínima, retraso de reintento, whitelist, blacklist y mundos excluidos. Una whitelist vacía permite todos los materiales; al añadir materiales, solo esos se fusionan. El historial de BlockLimiter conserva hasta 512 cambios recientes en memoria, con actividad agregada por material y navegación a coordenadas solo si el chunk ya está cargado.

#### Límites por tipo y mundo

Además de los límites por categoría, `entity-limiter.per-world.types.<mundo>` permite establecer un máximo para una entidad concreta (por ejemplo `VILLAGER: 30`). El límite exacto por tipo tiene prioridad sobre el límite de categoría de ese mundo. Un override explícito `0` desactiva el límite heredado para esa categoría o tipo en ese mundo; una clave no declarada hereda el valor global. Se configura desde Herramientas → Límites por mundo y tipo. Los contadores por tipo se mantienen incrementalmente y la consulta del límite es O(1); no provoca escaneos de entidades.

### 13.2 Unión de ítems (`item-stacking`)

Agrupa ítems iguales del suelo cercanos en pilas más grandes, reduciendo entidades. Solo fusiona entidades asentadas, con gravedad, no incendiadas y sin estados especiales administrados por otros plugins. Exige que coincidan invulnerabilidad, brillo, silencio, persistencia, envejecimiento, permisos de recogida, salud, dueño, lanzador, pickup delay, duración y contenido del ItemStack; además, no fusiona objetos persistentes, sin envejecimiento, de vida ilimitada, con owner o con recogida deshabilitada. La diferencia de edad máxima es 200 ticks y la pila resultante conserva la edad más joven dentro de ese margen. Dispara `ItemMergeEvent` y respeta los plugins que cancelen la fusión; tampoco fusiona entidades marcadas con scoreboard tags. La búsqueda espacial revisa como máximo 128 candidatos por comprobación; en chunks extremadamente densos puede dejar alguna fusión pendiente para comprobaciones posteriores, pero nunca modifica ni elimina objetos por superar ese presupuesto.

```yaml
item-stacking:
  radius: 3.0              # radio (bloques) para unir ítems iguales (0,5–16)
  max-amount: 0            # tope por pila; 0 = el máximo del propio objeto
  min-age-ticks: 0         # edad mínima del ítem antes de unirse
  recheck-delay-ticks: 20  # espera entre comprobaciones
  whitelist: []            # si NO está vacía, solo estos materiales se unen
  blacklist: []            # estos materiales nunca se unen
  disabled-worlds: []
```

#### Regiones 3D de redstone

Además de límites globales por bloque y chunk, `redstone-limiter.regions` permite definir hasta 128 regiones cúbicas por mundo con coordenadas inclusivas X/Y/Z y umbrales propios por mecanismo. Los límites regionales se aplican junto con los globales; las exclusiones de mundo, bloque y chunk prevalecen. `piston-max-moved-blocks` permite cancelar extensiones/retracciones que intenten mover más bloques que el umbral (0 = desactivado). Las regiones se pueden crear, editar y borrar desde Herramientas → Regiones de redstone; los límites por mecanismo se editan desde el mismo menú. (No se fuerza la carga de chunks ni se escanean bloques).

### 13.3 Limitador de redstone (`redstone-limiter`)

Controla mecanismos que se activan demasiadas veces (relojes, granjas mal diseñadas) contando activaciones por
**ventana de tiempo**, por bloque y por chunk. Solo reacciona a eventos; no consume recursos en reposo.

```yaml
redstone-limiter:
  mode: ALERT          # ALERT = solo avisa | LIMIT = cancela las activaciones en exceso
  window-ticks: 20     # ventana de observación (20 ticks = 1 s)
  mechanisms:
    PISTON:       { per-block: 40, per-chunk: 400 }
    STICKY_PISTON:{ per-block: 40, per-chunk: 400 }
    DISPENSER:    { per-block: 20, per-chunk: 200 }
    DROPPER:      { per-block: 20, per-chunk: 200 }
    OBSERVER:     { per-block: 40, per-chunk: 600 }
    REPEATER:     { per-block: 60, per-chunk: 800 }
    COMPARATOR:   { per-block: 60, per-chunk: 800 }
  exempt-worlds: []
  exempt-blocks: []    # formato "mundo,x,y,z"
  exempt-chunks: []    # formato "mundo,chunkX,chunkZ"
```

La memoria de contadores está acotada a 65.536 claves por ámbito. Si se alcanza el máximo, las claves nuevas se
tratan como excedidas: el modo **LIMIT** las bloquea y **ALERT** genera la alerta habitual hasta que expiren
contadores antiguos. Es un comportamiento de fallo seguro para evitar crecimiento de memoria sin límite.

> **Recomendación:** empieza en **`ALERT`** unos días, mira qué se avisa y solo entonces pasa a **`LIMIT`** (que
> puede romper máquinas legítimas muy rápidas).

### 13.4 Limitador de bloques (`block-limiter`) — *desactivado por defecto*

Limita cuántos bloques de un material puede haber **por chunk** (útil en SkyBlock/Factions: tolvas, cofres…).
Para usarlo: enciéndelo en `modules.yml` (`block-limiter: true`).

```yaml
block-limiter:
  cache-max-chunks: 2048        # chunks recordados para no re-escanear
  rescan-interval-seconds: 600  # cada cuánto se recuenta
  per-chunk:
    HOPPER: 100
    CHEST: 200
    PISTON: 100
    STICKY_PISTON: 100
    CACTUS: 200
  per-area: { radius-chunks: 0, limits: {} }
  worlds: {}
  disabled-worlds: []
```

Cuando un jugador intenta superar el límite, **no puede colocar** más de ese bloque en ese chunk (no se elimina
ningún bloque existente). También comprueba la colocación de agua, lava y polvo de nieve mediante cubos y dispensers; llenar cubos invalida el conteo de la fuente. Los droppers que solo expulsan cubos no se confunden con dispensers. Los jugadores con `sourcecore.limits.bypass` están exentos. `per-area` suma los chunks del cuadrado configurado (hasta 3 de radio) y `worlds` permite límites por chunk
distintos por mundo. En `block-limiter.worlds.<mundo>.<material>`, un valor positivo reemplaza el global y un `0` explícito desactiva el límite heredado por chunk para ese material en ese mundo; una clave ausente hereda el global. El límite por área sigue aplicándose de forma independiente. La GUI de **Configuración → Bloques** permite editar el radio, los límites por área y los
límites específicos de cada mundo, además de los límites por chunk. Solo se inspeccionan chunks ya cargados:
SourceCore nunca fuerza su carga. Por ello, los chunks vecinos descargados no contribuyen al conteo del área;
este límite no debe tratarse como un total global exacto de bloques del mundo. El primer conteo de un chunk y los
chunks sin caché de un área se escanean sincrónicamente en el hilo principal; radio 3 puede inspeccionar hasta 49
chunks cargados en una colocación. En servidores activos, empieza con radio 0 o 1 y mide antes de ampliarlo. Si WorldEdit u otro plugin cambia bloques sin emitir eventos Bukkit, ejecuta `/sourcecore reload` en baja actividad para invalidar los conteos almacenados; los chunks se volverán a contar de forma diferida al necesitarlos.

---

## 14. Limpieza segura

Módulo `cleanup`. Elimina ítems del suelo y mobs sobrantes **siempre con vista previa y confirmación**.

```
/sourcecore cleanup items      ← prepara limpiar ítems
/sourcecore cleanup mobs       ← prepara limpiar mobs
/sourcecore cleanup preview    ← muestra qué se eliminaría, sin tocar nada
/sourcecore cleanup confirm    ← confirma y ejecuta
```

(También hay menú: `/sourcecore` → Herramientas → Limpieza.)

Salvaguardas: nunca elimina ítems de `exclude-items`, recursos valiosos apilables si `protect-valuable-items` está activo (por defecto sí), objetos/mobs **cerca de jugadores** ni ítems más jóvenes que `item-min-age-seconds`. También protege pilas anómalas por encima del máximo, objetos no apilables, cualquier ItemMeta, nombre, PDC, owner asignado, estado persistente, vida ilimitada, sin envejecimiento, recogida deshabilitada o cualquier pickup delay positivo. Los mobs bebé, bosses, domesticados, persistentes, equipados, con nombre, leash, pasajeros, vehículo, PDC o scoreboard tags también quedan protegidos; los zorros con jugadores de confianza se consideran mascotas y no se eliminan. La confirmación conserva exactamente los candidatos de la vista previa y vuelve a validar cada entidad antes de eliminarla. El límite seguro es 20.000 candidatos por operación; si se supera, reduce el alcance o divide la limpieza. El escaneo de vista previa es síncrono y solo inspecciona entidades cargadas: úsalo en momentos de baja actividad. La confirmación caduca si tardas demasiado.

```yaml
cleanup:
  protect-valuable-items: true      # protege recursos valiosos apilables incluso en configs antiguas
  item-min-age-seconds: 60          # edad mínima para poder limpiarse
  confirm-timeout-seconds: 60       # tiempo para confirmar
  protect-near-players-radius: 32.0 # radio protegido alrededor de jugadores
  batch-size: 200                   # entidades por tick (evita tirones)
  exclude-items: []                 # materiales adicionales que nunca se eliminan
```

> `protect-valuable-items: true` protege una lista interna de recursos habituales y también se aplica a configuraciones antiguas. Añade en `exclude-items` otros materiales propios de tu servidor (nombres de `Material` de Bukkit en mayúsculas).

---

## 15. Protección

Módulo `protection`. **No es un anticheat ni una protección a nivel de paquetes**: son límites básicos, basados en
eventos de Bukkit, contra ráfagas de acciones y casos concretos.

```yaml
protection:
  log-to-console: true     # registrar infracciones en consola
  notify-staff: true       # avisar al staff (alertas)
  rate-limits:
    enabled: true
    # tasa sostenida por segundo y jugador; la ráfaga máxima equivale al límite (0 = sin límite):
    # interact incluye interacción con bloques y entidades; inventory-click incluye clicks y drags.
    interact: 40
    inventory-click: 60
    drop: 30
    command: 10
    block-place: 40
  ender-pearls:
    cooldown-seconds: 0    # espera entre perlas (0 = sin espera; usa el cooldown nativo del objeto)
    block-endermites: false
    disabled-worlds: []    # mundos donde el teletransporte con perla se cancela
  items:
    detect-oversized: true # detecta pilas con más unidades que su máximo
    split-oversized: true  # divide en pilas válidas; si el drop se cancela, intenta el ender chest
```

- **Límites de frecuencia:** cubren interacciones con bloques y entidades, clicks y drags de inventario, comandos, drops y colocación. Usan un bucket de tokens con recarga continua: la ráfaga inicial máxima equivale al límite configurado y después se recupera a esa tasa por segundo, evitando el doble pico en el borde de ventanas fijas. Los intentos se contabilizan incluso si otro plugin cancela el evento; al agotar tokens, las acciones sobrantes se **cancelan** (no se expulsa a nadie) y se registra una infracción.
- **Perlas de ender:** enfriamiento opcional, bloqueo de endermites y mundos donde no se permite teletransportarse.
- **Pilas anómalas:** al detectar (al entrar al servidor, en clics de inventario o al recoger objetos) una pila mayor que su máximo, el
  inventario del jugador (inventario principal, armadura, mano secundaria y cursor) se revisa **en el siguiente tick**,
  nunca dentro del evento (evita duplicaciones). La pila se **divide** en pilas válidas: las unidades sobrantes van al
  inventario y, si no caben, **se dejan en el suelo junto al jugador**. Si otro plugin cancela el spawn, se intenta guardar el sobrante en el ender chest; si también está lleno, se registra un error crítico para revisión manual. Con
  `split-oversized: false` solo se detecta y se avisa (no se modifica nada y no cuenta como división).
  Por seguridad, la división automática se limita a **256 pilas adicionales por revisión completa del inventario** y nunca más de 256 por pila. Si una pila
  supera el presupuesto disponible, se deja intacto y se registra un aviso para revisión manual: no se intenta crear miles o millones
  de objetos en memoria. Al entrar se realiza una revisión única, diferida un tick; después se revisa por clics y
  recogidas. No hay escaneos globales ni tareas periódicas por jugador.
- Los jugadores con `sourcecore.protection.bypass` están exentos.

Panel de estadísticas: `/sourcecore` → **Protección** (infracciones, apariciones bloqueadas, objetos unidos, redstone
y bloques denegados).

---

## 16. Idiomas y editor de traducciones

### Idiomas incluidos

- `es_ES` — Español (por defecto)
- `en_US` — Inglés

Cada jugador elige el suyo con `/language en_US` (o desde `/preferences`). `/language reset` vuelve al del
servidor.

**Cadena de respaldo:** si a un idioma le falta un texto, SourceCore busca en este orden: idioma del jugador →
idioma por defecto del servidor → `es_ES` → `en_US`. Así nunca verás claves rotas.

Idioma por defecto e idiomas disponibles:

```yaml
language:
  default: es_ES
  enabled:
    - es_ES
    - en_US
```

### Gestor de idiomas (GUI)

```
/sourcecore language
```

Para cada idioma puedes: **establecer como predeterminado, activar/desactivar, editar, ver claves que faltan,
comparar con otro, previsualizar, duplicar, exportar, restaurar** (idiomas incluidos) o **eliminar** (los
personalizados).

**Crear un idioma nuevo:** duplica `es_ES` o `en_US` desde el gestor, ponle un código (p. ej. `fr_FR`), y
tradúcelo desde el editor.

Si un archivo de idioma contiene YAML inválido, SourceCore lo conserva con sufijo `.broken-*`; para `es_ES` y `en_US` restaura el recurso incluido en el JAR y mantiene el idioma disponible. La carpeta `lang` y sus operaciones de importación/exportación no siguen enlaces simbólicos fuera del directorio del plugin.

### Editor de traducciones (en el juego)

Elige un idioma → **Editar** → una de las **13 categorías**: General, Comandos, Errores, Jugador, AFK,
Rendimiento, Entidades, Protección, Alertas, GUI, Confirmaciones, Notificaciones, Sistema.

Verás cada texto con el original en español, en inglés y el actual, y su estado (**ok / modificado / falta**).
Clic izquierdo = editar (escribes el texto nuevo en el chat); clic derecho = restaurar el original.

### Formato de los textos (MiniMessage)

Los textos usan **MiniMessage**:

| Quieres | Escribes |
|---|---|
| Color | `<green>texto</green>` o `<#ff8800>texto` |
| Negrita / cursiva | `<bold>…</bold>` / `<italic>…</italic>` |
| Salto de línea | `<newline>` |

Los textos entre `<…>` que **no** son estilos (como `<player>` o `<value>`) son **marcadores**: SourceCore los
reemplaza al mostrar el mensaje. **No los borres ni cambies su nombre**, o saldrá un hueco.

---

## 17. Copias de seguridad y restauración

- Cada vez que SourceCore **guarda** un archivo de configuración (desde la GUI, el asistente o el asesor), crea
  antes una copia en `plugins/SourceCore/backups/`.
- Se conservan las últimas `backups.keep` copias por archivo (10 por defecto).
- Para restaurar: `/sourcecore` → **Herramientas → Copias de seguridad** → elige el archivo → confirma. SourceCore
  recarga los módulos afectados.
- Si algo va mal con un archivo editado a mano, restaura la última copia desde ese mismo menú.
- Los ajustes también pueden **restaurarse a los valores por defecto** desde el editor de configuración.
- Si un YAML está dañado, SourceCore conserva el original como `*.broken-*` y restaura el recurso del JAR. Los archivos de configuración y la carpeta de backups rechazan enlaces simbólicos; una recarga con errores no aplica parcialmente los demás archivos.

---

## 18. Comando /sourcecore completo

Alias: `/sc`, `/score`. Todos los subcomandos se autocompletan con `Tab`.

| Subcomando | Qué hace | Permiso |
|---|---|---|
| `/sourcecore` | Abre el panel principal | `sourcecore.use` |
| `help` | Ayuda | `sourcecore.use` |
| `info` | Versión y estado | `sourcecore.use` |
| `setup` | Asistente de 7 pasos | `sourcecore.setup` |
| `reload` | Recarga configuración | `sourcecore.reload` |
| `settings` | Editor de configuración (GUI) | `sourcecore.admin` |
| `modules [list\|enable\|disable] [id]` | Gestiona módulos | `sourcecore.modules` |
| `performance` | Panel de rendimiento | `sourcecore.performance` |
| `optimize [list\|apply\|confirm]` | Asesor de optimización | `sourcecore.optimize` |
| `diagnose` | Diagnóstico | `sourcecore.diagnose` |
| `entities` | Analizador de entidades | `sourcecore.performance` |
| `chunks` | Analizador de chunks | `sourcecore.performance` |
| `cleanup [items\|mobs\|preview\|confirm]` | Limpieza segura | `sourcecore.cleanup` |
| `alerts` | Historial de alertas | `sourcecore.alerts` |
| `language` | Gestor de idiomas | `sourcecore.language` |

---

## 19. Permisos

Los valores por defecto están declarados en `plugin.yml`. Todos llevan el prefijo `sourcecore.`.
Usa un plugin de permisos (p. ej. LuckPerms) para concederlos o quitarlos.

### Para todos los jugadores (por defecto `true`)

`use`, `player`, `dispose`, `ping`, `ping.others`, `seen`, `playtime`, `playtime.others`, `near`, `list`,
`compass`, `depth`, `ptime`, `pweather`, `preferences`, `preferences.language`, `afk`, `sit`, `serverinfo`,
`world`, `rules`, `help`, `guide`.

### Solo operadores (por defecto `op`)

| Grupo | Permisos |
|---|---|
| Administración | `admin` (agrupa los administrativos), `setup`, `reload`, `modules`, `performance`, `optimize`, `diagnose`, `cleanup`, `alerts`, `language` |
| Mesas virtuales | `craft`, `anvil`, `grindstone`, `loom`, `stonecutter`, `cartography`, `smithing`, `enderchest`, `enderchest.others` |
| Utilidades | `hat`, `heal`, `feed`, `fly`, `speed`, `god`, `ext`, `repair`, `repair.all`, `more` |
| Sobre otros | `player.others`, `heal.others`, `feed.others`, `fly.others`, `speed.others`, `god.others`, `ext.others`, `afk.others` |
| Información sensible | `whois`, `whois.ip`, `whois.location`, `world.seed` |
| Exenciones | `protection.bypass`, `limits.bypass` |

### Especial

- `sourcecore.afk.exempt` → **`false`** por defecto: quien lo tenga no pasa a AFK automáticamente.

**Ejemplo con LuckPerms** (dar las mesas virtuales al grupo `vip`):

```
/lp group vip permission set sourcecore.craft true
/lp group vip permission set sourcecore.anvil true
```

---

## 20. PlaceholderAPI

Si tienes **PlaceholderAPI**, SourceCore registra el identificador `sourcecore`. Solo responden los datos de
**módulos activos** (si el módulo está apagado, el placeholder no devuelve nada).

| Placeholder | Devuelve | Módulo |
|---|---|---|
| `%sourcecore_afk%` | Si el jugador está AFK | `afk` |
| `%sourcecore_idle_seconds%` | Segundos sin actividad | `afk` |
| `%sourcecore_ping%` | Latencia | `player-info` |
| `%sourcecore_playtime%` | Tiempo de juego | `player-info` |
| `%sourcecore_god%` | Si tiene modo invulnerable | `player-utilities` |
| `%sourcecore_language%` | Idioma del jugador | `preferences` |
| `%sourcecore_sounds%` | Si tiene sonidos activados | `preferences` |
| `%sourcecore_tps%` | TPS | `performance` |
| `%sourcecore_mspt%` | MSPT | `performance` |
| `%sourcecore_memory_percent%` | % de memoria usada | `performance` |

Úsalos en scoreboards, tablist, chat, etc., según los plugins que tengas. Para probarlos:
`/papi parse me %sourcecore_ping%`.

---

## 21. Para desarrolladores: API y eventos

```java
SourceCoreApi api = Bukkit.getServicesManager().load(SourceCoreApi.class);
api.modules();      // módulos: ids, estado
api.players();      // información de jugadores
api.afk();          // estado AFK
api.preferences();  // preferencias
api.language();     // idiomas
api.performance();  // último snapshot de rendimiento
api.entities();     // entidades seguidas
api.utilities();    // formatDuration, isGod

// Preferencias del jugador (se persisten en SQLite)
api.preferences().setSounds(player, false);
api.preferences().setNotifications(player, true);
api.preferences().setActionBar(player, true);
api.preferences().setHidePlayers(player, false);
api.language().setLanguage(player, "en_US");
```

Todos los servicios son seguros si el módulo correspondiente está apagado (devuelven valores vacíos/por defecto; los setters no hacen cambios).

**Eventos** (paquete `dev.sourcecore.api.event`): `AfkEnterEvent`, `AfkExitEvent`, `PreferenceChangedEvent`,
`LanguageChangedEvent`, `PerformanceAlertEvent`, `ModuleStateChangedEvent`.

Añade SourceCore como dependencia opcional (`softdepend: [SourceCore]`) en tu `plugin.yml`.

---

## 22. Base de datos

SourceCore guarda datos (jugadores, preferencias, alertas) en **SQLite** (`data.db`), sin necesidad de
instalar nada: el driver `sqlite-jdbc` va **incluido en el JAR** (Maven Shade, con los servicios JDBC
conservados) y se carga con el ClassLoader del plugin. La base usa migraciones versionadas, sentencias preparadas y
transacciones. Todas las operaciones se hacen en un **hilo aparte**, así que no provocan lag.

```yaml
sqlite:
  file: data.db          # nombre del archivo dentro de plugins/SourceCore/
  wal: true              # modo WAL: más rápido y seguro ante cortes
  busy-timeout-ms: 5000  # espera máxima si la base está ocupada
```

Los cambios de este archivo requieren **reiniciar**. Para una copia de seguridad de los datos, **detén el servidor
y copia `data.db`** (y los archivos `data.db-wal`/`data.db-shm` si existen).

---

## 23. Recetas: configuraciones listas para copiar

### 🟢 “Quiero lo básico y que funcione”
1. Ejecuta `/sourcecore setup`, perfil **General-purpose**, intensidad **Equilibrado**.
2. Finaliza. No toques nada más.

### 🏝️ Servidor SkyBlock
1. `/sourcecore setup` → perfil **SkyBlock**.
2. Se activa `block-limiter` y los límites bajos de entidades/bloques.
3. Revisa `limits.yml → block-limiter.per-chunk` y ajusta a tu gusto.

### ⚔️ Servidor Factions
1. Perfil **Factions** (redstone en `LIMIT`, perlas con 10 s de espera).
2. Revisa los avisos del limitador de redstone la primera semana; si un jugador legítimo se queja, añade su
   chunk a `exempt-chunks`.

### 🎮 Servidor de minijuegos
1. Perfil **Minigames** (apaga AFK, guía y limitadores).
2. Si usas un plugin de minijuegos propio, esto evita interferencias.

### 🐢 “Mi servidor va lento”
1. `/sourcecore performance` → mira TPS y MSPT.
2. `/sourcecore diagnose` → lee los problemas señalados.
3. `/sourcecore chunks` y `/sourcecore entities` → localiza acumulaciones.
4. `/sourcecore optimize list` → revisa recomendaciones y aplica con `apply` + `confirm`.
5. `/sourcecore cleanup preview` → comprueba si hay muchos ítems/mobs sueltos.
6. Reinicia si alguna recomendación lo indica.

### 🛡️ Evitar granjas de aldeanos gigantes

```yaml
# limits.yml
entity-limiter:
  per-chunk:
    types:
      VILLAGER: 20
```

### 🚫 No quiero que SourceCore sustituya /help ni /list

```yaml
# config.yml
commands:
  override-builtin: false
```

---

## 24. Solución de problemas y preguntas frecuentes

**El plugin no arranca / sale error rojo en consola**
- Comprueba que usas **Paper 1.21.11** y **Java 21** (`java -version`).
- Si editaste un `.yml` a mano, probablemente hay un error de sangría. Restaura la copia de seguridad.

**Un comando no existe o dice “comando desconocido”**
- Mira si su **módulo está encendido** (`/sourcecore modules list`).
- Comprueba tu **permiso** (ver [Permisos](#19-permisos)). Muchas utilidades son solo para OP por defecto.

**Cambié un valor en un archivo y no pasa nada**
- Ejecuta `/sourcecore reload`. Los ajustes de `storage.yml` necesitan **reiniciar**.
- Comprueba que editaste el archivo correcto y respetaste la sangría.

**Los textos salen con códigos raros (`<red>`) o faltan huecos**
- Un texto de idioma se rompió. Restáuralo desde el editor de traducciones (clic derecho en la clave) o restaura el
  idioma desde el gestor.

**Me sale “jugador no encontrado”**
- Algunos comandos solo funcionan con jugadores conectados; `/seen` y `/playtime` funcionan con jugadores que
  se conectaron alguna vez.

**El limitador de redstone rompe una máquina legítima**
- Cambia a `mode: ALERT`, o añade el chunk/bloque a `exempt-chunks`/`exempt-blocks`, o sube sus valores.

**El limitador de entidades no deja nacer mobs**
- Revisa `limits.yml → entity-limiter` y sube el límite de esa categoría, o pon el mundo en `disabled-worlds`.
  Recuerda que los motivos `SPAWNER_EGG`, `COMMAND`, `BREEDING` y `CUSTOM` están exentos por defecto.

**Un jugador de confianza se queja de los límites de velocidad**
- Dale `sourcecore.protection.bypass` o sube el valor correspondiente en `protection.rate-limits`.

**¿Puedo desactivar el plugin por partes?**
- Sí: es justo para lo que sirven los **módulos**.

**¿Es seguro el análisis de chunks?**
- Sí: es incremental y **nunca fuerza la carga de chunks**.

**¿Hay que reiniciar para cambiar el idioma?**
- No. `/language` (jugador) o el gestor de idiomas (servidor) lo aplican al instante.

**Quiero reportar un fallo**
- Incluye: versión de Paper, versión de SourceCore, el fragmento de `latest.log` con el error y qué estabas
  haciendo.

---

## 25. Compatibilidad, limitaciones y compilación

**Compatibilidad**

- **Solo Paper 1.21.11 y Java 21.** SourceCore usa APIs específicas de Paper; **no es compatible con Spigot ni con
  Bukkit puro**. No usa NMS, CraftBukkit interno ni reflexión frágil.
- **PlaceholderAPI** y **Spark** son opcionales. SourceCore no depende de ningún otro plugin (ni de otros plugins
  «Source»): su API se usa a través del `ServicesManager` de Bukkit.

**Limitaciones conocidas**

- El limitador de entidades solo controla **criaturas vivas** en apariciones por los motivos configurados; ítems,
  orbes, vehículos, proyectiles y armor stands solo se analizan.
- No hay *mob stacking*: no está implementado.
- El recuento de entidades por chunk **no es instantáneo** para entidades que se mueven (ver 13.1) y los límites por
  radio son una aproximación por chunks. Tras activar el seguimiento hay una breve población inicial.
- Las métricas dependen de la plataforma: si la JVM no ofrece la carga de CPU, el panel muestra «-» en lugar de
  inventar un valor. Para perfilar a fondo, usa **Spark** (SourceCore lo recomienda, no lo sustituye).
- La protección no es un anticheat.
- La rama candidata se compila con Java 21 y se verifica mediante GitHub Actions. Todavía no se ha validado esta versión en un servidor Paper real con jugadores; no se debe considerar producción hasta completar esa prueba.

**Compilar y publicar (GitHub Actions)**

`.github/workflows/build.yml` se ejecuta en cada push a `main` y en cada tag `v*`: instala Java 21, ejecuta
`mvn clean package` (sin pruebas automatizadas), valida todos los YAML y la paridad de claves/placeholders ES/EN, verifica el JAR y sube los artefactos. Los PR solo reciben permisos
de lectura y ejecutan el build; no pueden publicar releases. Un job separado recibe `contents: write` únicamente en
push/tag y crea la **release** `vX.Y.Z` con `SourceCore-x.x.x.jar` y `SourceCore-x.x.x-source.zip`. Si la release ya
existe **no se duplica**; para una nueva, sube la versión del `pom.xml`. El workflow usa checkout v7, setup-java v6 y
upload/download-artifact v6 (Node.js 24).

---

## 26. Glosario

| Término | Significado |
|---|---|
| **AFK** | “Away from keyboard”: jugador ausente. |
| **Chunk** | Bloque de mundo de 16×16 bloques de base (toda la altura). Es la unidad con la que el servidor carga el mundo. |
| **Entidad** | Todo lo que se mueve o existe como objeto: mobs, ítems del suelo, vagonetas, marcos, flechas… |
| **TPS** | Ticks por segundo. 20 = servidor perfecto. Menos de 17 = lag notable. |
| **MSPT** | Milisegundos que tarda cada tick. Debe quedar bajo 50 ms. |
| **Hotspot** | Zona (chunk) con una acumulación anormal de entidades. |
| **GUI** | Interfaz gráfica dentro del juego (menús de inventario). |
| **Módulo** | Función del plugin que se puede encender/apagar. |
| **Perfil** | Conjunto de ajustes recomendados para un tipo de servidor. |
| **MiniMessage** | Formato de texto con etiquetas `<color>` que usa Paper/Adventure. |
| **Marcador (placeholder)** | Texto entre `<…>` que el plugin sustituye por un dato (jugador, número…). No confundir con PlaceholderAPI. |
| **PlaceholderAPI** | Plugin que permite usar datos de unos plugins dentro de otros con `%nombre%`. |
| **SQLite** | Base de datos en un solo archivo; no requiere instalar nada. |
| **YAML** | Formato de los archivos de configuración; se basa en **sangría con espacios**. |
| **Bypass** | Permiso que exime a un jugador de una restricción. |
| **Rollback** | Volver a una versión anterior (de una copia de seguridad). |

---

*SourceCore — licencia MIT. Esta guía describe las funciones implementadas en el código del proyecto; el plugin
aún no ha pasado su primera compilación real en GitHub Actions.*
