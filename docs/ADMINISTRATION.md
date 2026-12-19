# Administración diaria

## 1. Panel principal y comandos administrativos

Los comandos de administración se ejecutan desde el juego o la consola cuando corresponda. Para los menús interactivos necesitas entrar como jugador.

| Comando | Uso |
|---|---|
| `/sourcecore` | Abre el panel principal |
| `/sourcecore help` | Lista subcomandos |
| `/sourcecore info` | Versión e integraciones detectadas |
| `/sourcecore setup` | Asistente inicial |
| `/sourcecore settings` | Editor de configuración |
| `/sourcecore modules` | Lista/gestiona módulos |
| `/sourcecore performance` | Métricas de rendimiento |
| `/sourcecore diagnose` | Diagnóstico guiado |
| `/sourcecore optimize` | Recomendaciones de optimización |
| `/sourcecore entities` | Analizador de entidades |
| `/sourcecore chunks` | Analizador de chunks |
| `/sourcecore alerts` | Historial de alertas |
| `/sourcecore cleanup preview` | Vista previa de limpieza |
| `/sourcecore cleanup confirm` | Confirma la limpieza pendiente |
| `/sourcecore reload` | Recarga los archivos compatibles |

Para conocer la sintaxis exacta de un subcomando en tu versión, utiliza `/sourcecore help`.

## 2. Comandos de jugador

| Comando | Función |
|---|---|
| `/craft`, `/anvil`, `/grindstone`, `/loom` | Estaciones virtuales |
| `/stonecutter`, `/cartography`, `/smithing`, `/enchanting` | Otras estaciones virtuales |
| `/enderchest [jugador]` | Cofre de ender propio o autorizado |
| `/hat`, `/dispose`, `/more` | Utilidades de objetos |
| `/heal [jugador]`, `/feed [jugador]` | Curar o alimentar |
| `/fly [jugador]`, `/god [jugador]`, `/ext [jugador]` | Estados del jugador |
| `/speed <0-10> [fly|walk] [jugador]` | Velocidad |
| `/repair [hand|all]` | Reparación |
| `/ping [jugador]`, `/seen <jugador>` | Latencia y última conexión |
| `/playtime [jugador]`, `/near [radio]` | Tiempo de juego y cercanía |
| `/whois <jugador>` | Información de jugador |
| `/preferences`, `/language` | Preferencias e idioma |
| `/ptime <day|noon|night|midnight|ticks|reset>` | Hora personal |
| `/pweather <clear|rain|reset>` | Clima personal |
| `/afk`, `/sit` | Estado AFK y sentarse |
| `/serverinfo`, `/world [mundo]`, `/rules`, `/guide` | Información y guía |

Los comandos pueden no estar disponibles si su módulo está apagado o el jugador no tiene el permiso requerido.

## 3. Permisos

La forma más sencilla de administrar permisos es con un gestor como LuckPerms. SourceCore define el nodo general `sourcecore.admin`, que hereda permisos administrativos, y `sourcecore.player`, que agrupa utilidades de bajo riesgo.

### Nodos principales

| Permiso | Uso |
|---|---|
| `sourcecore.use` | Ayuda e información básica |
| `sourcecore.admin` | Grupo administrativo de SourceCore |
| `sourcecore.setup` | Asistente de configuración |
| `sourcecore.reload` | Recargar configuración |
| `sourcecore.modules` | Gestionar módulos |
| `sourcecore.performance` | Paneles y análisis |
| `sourcecore.optimize` | Asesor de optimización |
| `sourcecore.diagnose` | Diagnóstico |
| `sourcecore.cleanup` | Limpieza manual |
| `sourcecore.alerts` | Consultar alertas |
| `sourcecore.language` | Gestor de idiomas |
| `sourcecore.player` | Grupo de utilidades de jugador |
| `sourcecore.player.others` | Aplicar utilidades a otros |
| `sourcecore.protection.bypass` | Exención de límites de tasa de protección |
| `sourcecore.limits.bypass` | Exención del límite de bloques por chunk |
| `sourcecore.afk.exempt` | Exención de AFK |
| `sourcecore.whois.ip` | Ver IP en `/whois` |
| `sourcecore.whois.location` | Ver ubicación en `/whois` |
| `sourcecore.repair.all` | Reparar inventario completo |
| `sourcecore.world.seed` | Ver semilla del mundo |

Hay permisos específicos adicionales para acciones como curar, alimentar, volar, cambiar velocidad o abrir el cofre de ender de otro jugador. Revisa `src/main/resources/plugin.yml` de la versión instalada para obtener el inventario completo.

### Ejemplo de asignación con LuckPerms

Dar el grupo de utilidades de bajo riesgo al rango default:

```
/lp group default permission set sourcecore.player true
```

Dar administración completa solo al grupo de administradores:

```
/lp group admin permission set sourcecore.admin true
```

No asignes `sourcecore.admin` ni permisos de IP/ubicación a jugadores comunes. Comprueba la herencia de tus grupos para evitar que un rango herede permisos sensibles accidentalmente.

## 4. Comandos con namespace

Si otro plugin ya registra un comando como `/help` o `/list`, SourceCore puede mantener su comando con namespace, por ejemplo:

```
/sourcecore:help
/sourcecore:list
```

Es normal y no significa que SourceCore haya fallado. La opción `commands.override-builtin` controla la sustitución de comandos integrados del servidor; mantenla desactivada salvo que sepas qué comando quieres reemplazar.

## 5. PlaceholderAPI

PlaceholderAPI es opcional. Si lo instalas, SourceCore registra sus placeholders propios. Comprueba los placeholders disponibles en la documentación o comando de ayuda de la versión instalada; no copies placeholders de otra versión sin verificarlos.

Si no utilizas PlaceholderAPI, SourceCore sigue funcionando: simplemente no estarán disponibles las integraciones que dependen de él.

## 6. Idiomas y traducciones

Idiomas incluidos:
- `es_ES`: español.
- `en_US`: inglés.

El administrador define el idioma predeterminado y cuáles están habilitados en `config.yml`. El jugador puede cambiar su preferencia con `/language` si el módulo y el permiso están disponibles.

Los textos usan MiniMessage. Edita los archivos de `lang/` con cuidado y conserva los marcadores como `<player>`, `<world>` y otros nombres entre ángulos. Si eliminas un marcador requerido, el mensaje puede dejar de mostrar información correctamente.

## 7. Copias de seguridad y restauración

La GUI de copias de seguridad permite restaurar la copia más reciente de un archivo de configuración. Antes de restaurar, revisa qué archivo vas a reemplazar.

- La restauración de un YAML puede requerir recarga.
- Si la recarga falla, el archivo puede estar restaurado en disco, pero los ajustes activos no habrán cambiado.
- Restaurar `storage.yml` requiere reiniciar para aplicar la configuración SQLite.
- La base de datos `data.db` no es una copia de configuración: respáldala por separado con el servidor detenido.

## 8. Rutina de mantenimiento recomendada

**Después de cada actualización**
- Revisa consola y versión.
- Comprueba módulos y diagnóstico.
- Prueba comandos y menús críticos.
- Revisa permisos y conflictos de comandos.

**Semanalmente**
- Revisa alertas y tendencias de MSPT.
- Usa spark para investigar problemas persistentes.
- Revisa espacio libre y copias de seguridad.
- Comprueba que las tareas de limpieza siguen siendo manuales y supervisadas.

**Antes de cambiar límites**
- Copia el archivo.
- Cambia un solo parámetro o grupo.
- Prueba con jugadores de prueba.
- Observa avisos y comportamiento normal.
- Revierte si afecta mecánicas legítimas.

## Administrative audit journal

SourceCore keeps an append-only SQLite audit journal for privileged operational changes. The `/sourcecore audit recent [amount]` command displays recent entries; `/sourcecore audit player <player-name-or-uuid> [amount]` filters by actor, including offline players resolved through the persistent player directory. Results are bounded to 100 rows and do not block the server thread while querying SQLite. The `sourcecore.audit` permission is granted to `sourcecore.admin` by default.

The journal stores actor UUID/name (console is represented without a UUID), action, target, outcome, bounded details and timestamp. Retention removes records older than 90 days and caps the table at 100,000 rows. Audit storage is separate from economy ledger history; it does not replace transaction receipts or security event evidence.

## Cosmetics administration

Players open the shared cosmetics catalog with `/cosmetics`. Staff with `sourcecore.cosmetics.admin` can reload the catalog and manage ownership:

```
/cosmetics reload
/cosmetics grant <player-or-uuid> <type> <id>
/cosmetics revoke <player-or-uuid> <type> <id>
/cosmetics status <player-or-uuid> <type> <id>
```

Types currently supported: `prefix`, `tag`, `namecolor`, `chatcolor`, `joinmsg`, `quitmsg`, `jointitle`, `glow`, `particle` and `arrowtrail`. Purchases are charged through the SourceCore economy ledger; the catalog currency and prices are configured in `cosmetics.yml`. Grant/revoke operations are audit logged.
