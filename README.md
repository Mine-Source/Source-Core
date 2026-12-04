# SourceCore

Plugin de utilidades modular para **Paper 1.21.11** (Java 21). Reúne utilidades de jugador, información, AFK,
preferencias personales, herramientas de servidor, un módulo de rendimiento (**SourcePerformance**) y protecciones
básicas, todo con una GUI de administración, un asistente de configuración y dos idiomas completos.

> English version: [README.en.md](README.en.md)

## ⚠️ Estado de la compilación

Este proyecto fue escrito y revisado de forma **estática**: **no se ha compilado ni se han ejecutado las pruebas en
ningún entorno local**. La **primera compilación real ocurre en GitHub Actions** (`.github/workflows/build.yml`).
Si esa primera ejecución encuentra errores de compilación o de pruebas, deben corregirse a partir de su salida.

## Requisitos

- Paper 1.21.11 (o compatible con su API)
- Java 21
- Opcional: **PlaceholderAPI** (placeholders) y **Spark** (si está presente, SourceCore no duplica su perfilado)

## Instalación

1. Descarga `SourceCore-x.x.x.jar` desde *Releases* (o desde los artefactos de Actions) y colócalo en `plugins/`.
2. Inicia el servidor. Se crean `config.yml`, `modules.yml`, `menus.yml`, `performance.yml`, `limits.yml`,
   `storage.yml` y `lang/es_ES.yml`, `lang/en_US.yml`, además de `data.db` (SQLite).
3. Ejecuta `/sourcecore setup` para el asistente de 7 pasos.

## Módulos

Cada módulo es independiente y se activa/desactiva desde `modules.yml`, `/sourcecore modules enable|disable <id>` o la
GUI. Al desactivarse libera sus comandos, listeners, tareas y servicios.

| Id | Contenido |
|---|---|
| `player-utilities` | Estaciones (`/craft /anvil /grindstone /loom /stonecutter /cartography /smithing`), `/enderchest /dispose /hat /heal /feed /fly /speed /god /ext /repair /more` |
| `player-info` | `/ping /seen /playtime /near /list /compass /depth /whois` |
| `preferences` | `/ptime /pweather /preferences /language`: hora y clima personales, visibilidad, sonidos, notificaciones e idioma por jugador |
| `afk` | `/afk`. Detección por marca de tiempo (sin tareas por jugador), eventos de entrada/salida |
| `interactions` | Sentarse en escaleras |
| `server-utilities` | `/serverinfo /world /rules /help` |
| `guide` | `/guide` con GUI y páginas configurables en `menus.yml` |
| `performance` | Monitor (TPS/MSPT/memoria), panel, analizadores de entidades y chunks, asesor de optimización, diagnóstico, alertas |
| `entity-limiter` | Límites de entidades por chunk (por categoría o tipo) |
| `item-stacking` | Fusión de ítems del suelo |
| `redstone-limiter` | Límites de activaciones de mecanismos por bloque y por chunk (modo `ALERT` o `LIMIT`) |
| `block-limiter` | Límite de bloques por chunk (desactivado por defecto) |
| `cleanup` | Limpieza segura de ítems y mobs con vista previa y confirmación |
| `protection` | Límite de frecuencia de acciones, reglas de ender pearl y validación de ítems. **No es un anticheat** |

## Comandos `/sourcecore` (alias `/sc`, `/score`)

`help`, `info`, `setup`, `reload`, `settings`, `modules [list|enable|disable]`, `performance`, `optimize [list|apply|confirm]`,
`diagnose`, `entities`, `chunks`, `cleanup [items|mobs|preview|confirm]`, `alerts`, `language`.

- Los analizadores de entidades y chunks trabajan de forma incremental y **nunca fuerzan la carga de chunks**.
- `optimize apply` crea una solicitud pendiente (60 s) y `optimize confirm` la aplica tras crear una copia de seguridad.
- La limpieza requiere confirmación explícita.

## GUI de administración

Panel principal, módulos, editor de configuración (cambios pendientes, validación, copias de seguridad, rollback,
restaurar valores por defecto y explicación de cada ajuste), presets, editores de límites, alertas, diagnóstico,
optimización, gestor de idiomas y editor de traducciones en el juego (13 categorías).

## Idiomas

`es_ES` (por defecto) y `en_US` completos. Cadena de respaldo: idioma del jugador → idioma por defecto → `es_ES` →
`en_US`. Los textos usan MiniMessage. Se pueden crear idiomas personalizados desde el Gestor de idiomas
(duplicar, editar, comparar, exportar).

## API y eventos

`SourceCoreApi` se registra en el `ServicesManager` de Bukkit:

```java
SourceCoreApi api = Bukkit.getServicesManager().load(SourceCoreApi.class);
```

Eventos: `AfkEnterEvent`, `AfkExitEvent`, `PreferenceChangedEvent`, `LanguageChangedEvent`,
`PerformanceAlertEvent`, `ModuleStateChangedEvent`.

## PlaceholderAPI

Identificador `sourcecore`. Solo responden los placeholders de módulos activos:
`%sourcecore_afk%`, `_idle_seconds`, `_ping`, `_playtime`, `_god`, `_language`, `_sounds`, `_tps`, `_mspt`,
`_memory_percent`.

## Permisos

Los valores por defecto están declarados en `plugin.yml`. Resumen:

- **Todos (`true`)**: `sourcecore.use`, `player`, `dispose`, `ping`, `seen`, `playtime`, `near`, `list`, `compass`,
  `depth`, `ptime`, `pweather`, `preferences`, `preferences.language`, `afk`, `sit`, `serverinfo`, `world`, `rules`,
  `help`, `guide` (todos con prefijo `sourcecore.`).
- **Solo OP**: `admin`, `setup`, `reload`, `modules`, `performance`, `optimize`, `diagnose`, `cleanup`, `alerts`,
  `language`, `craft` y demás estaciones, `enderchest`, `hat`, `heal`, `feed`, `fly`, `speed`, `god`, `ext`,
  `repair`, `more`, `whois` y las variantes `.others`, `.ip`, `.location`, `.seed`, `.all`.
- **Bypass (OP)**: `protection.bypass`, `limits.bypass`. **`afk.exempt`**: `false`.

`sourcecore.admin` agrupa los permisos administrativos.

## Almacenamiento

SQLite (`data.db`) con migraciones versionadas, sentencias preparadas y transacciones. Todas las operaciones se
ejecutan en un único hilo asíncrono dedicado, nunca en el hilo principal.

## Compilar

```bash
mvn -B clean verify
```

El JAR queda en `target/SourceCore-<versión>.jar`.

## Pruebas

Las pruebas JUnit cubren la lógica pura y la coherencia de los recursos: SQLite y migraciones, datos de jugador,
utilidades, ajustes y su coerción, archivos de idioma (claves idénticas, MiniMessage, marcadores), coherencia
código↔idioma↔permisos↔módulos↔comandos y el contrato del API.

**Limitación honesta:** el `pom.xml` no incluye una simulación de servidor (p. ej. MockBukkit), por lo que el
comportamiento que depende de un servidor real (AFK en vivo, fusión de ítems, límites en eventos, ciclo de vida de
módulos en ejecución) **no está cubierto por pruebas automáticas** y debe validarse en un servidor Paper.

## CI / Releases

`.github/workflows/build.yml`: en cada push a `main`/ramas de desarrollo y en PRs compila con Java 21, ejecuta las
pruebas, verifica el JAR y sube artefactos. En el primer push exitoso a `main` crea el tag `vX.Y.Z` (versión del
`pom.xml`) y una Release con `SourceCore-x.x.x.jar` y `SourceCore-x.x.x-source.zip`. Si el tag o la release ya
existen, no se duplican. Una versión nueva requiere subir la versión en `pom.xml`.

## Licencia

MIT, ver [LICENSE](LICENSE).
