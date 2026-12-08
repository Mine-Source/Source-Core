# Compatibilidad del ecosistema Mine Source

## Independencia y propiedad

SourceCore es instalable y operativo sin ningún otro plugin Mine Source. No declara dependencias duras ni blandas de SourceChat, SourceEconomy, SourceWarp, SourceAdmin o SourceGames. Sus integraciones externas (PlaceholderAPI y spark) son opcionales.

| Plugin | Propiedad funcional | Relación con SourceCore |
|---|---|---|
| SourceCore | Utilidades generales, rendimiento y protección operativa | Núcleo de utilidades; no administra economía, chat, homes, warps ni minijuegos |
| SourceAdmin | Staff, administración, reportes, auditoría y gestión avanzada | Puede actuar sobre jugadores desde su GUI; no necesita SourceCore |
| SourceChat | Chat, canales, filtros y comunicación | Independiente; SourceCore posee /ping y /rules |
| SourceEconomy | Saldos, monedas, pagos y mercados | SourceCore no mantiene ni modifica saldos |
| SourceWarp | Homes, warps, RTP, spawn y teletransportes | SourceCore no registra comandos de teletransporte |
| SourceGames | Eventos y minijuegos de arena | SourceCore no crea ni administra partidas |

Las herramientas de jugador de SourceAdmin son acciones administrativas contextualizadas en la ficha de un jugador; las utilidades de SourceCore son comandos y herramientas generales. No comparten almacenamiento ni se requieren mutuamente.

## Reglas de integración

- Ningún plugin Source es requisito de arranque de SourceCore.
- SourceCore no lee carpetas, bases de datos ni clases internas de los demás plugins.
- El servicio público de SourceCore se registra mediante Bukkit ServicesManager; los consumidores deben tratarlo como opcional y comprobar su presencia/capacidades.
- SourceEconomy es propietario del proveedor Vault de economía cuando se selecciona como proveedor. SourceChat, SourceWarp y SourceGames consumen Vault opcionalmente; no deben almacenar saldos paralelos.
- SourceCore no registra /pay, /mailbox, /home, /warp, /spawn, /tpa, /msg ni /chatmute. Los comandos /ping y /rules pertenecen a SourceCore.

## Coexistencia con SourceGames

SourceCore no necesita detectar SourceGames ni modificar su estado de partida. Los módulos de rendimiento tienen límites acotados y configurables:

- cleanup es manual: vista previa, confirmación explícita y lotes por tick; no elimina entidades automáticamente.
- block-limiter está desactivado por defecto.
- entity-limiter solo limita nuevas apariciones NATURAL por defecto; no elimina entidades existentes y no intercepta spawns de comandos, huevos, spawners o raids salvo configuración explícita.
- redstone-limiter inicia en modo ALERT; no cancela mecanismos hasta que el administrador elige LIMIT.
- item-stacking puede fusionar objetos soltados normales. Si una arena depende de entidades de objeto separadas, añade su mundo a limits.yml -> item-stacking.disabled-worlds.
- Para servidores centrados en minijuegos puede elegirse performance.yml -> profile: minigames.
- Los límites de frecuencia de protection son configurables. Si una mecánica necesita una tasa distinta, ajusta el límite concreto en vez de desactivar todo el módulo.

SourceGames mantiene el control automático de hora/clima desactivado por defecto para no sobrescribir mundos compartidos. Si el administrador lo activa en un mundo de arena, ese control será intencionalmente propietario de la hora y el clima de ese mundo.

## Verificación antes de producción

Instala cada plugin por separado y comprueba su arranque sin los demás. Después instala el conjunto y verifica los comandos propietarios, los módulos activados y los mundos de arena. Una integración opcional ausente debe degradarse sin impedir que los módulos nativos sigan funcionando.


La prueba de frontera del plugin descriptor cubre la ausencia de dependencias entre SourceCore y sus cinco plugins pares, además de impedir que SourceCore reclame comandos de economía, chat o teletransporte.


### SourceGames active-session snapshot contract

SourceCore has no dependency on SourceGames. Its targeted player utility commands (`heal`, `feed`, `ext`, `god`, `fly` and `speed`) respect the optional Bukkit metadata marker `sourcegames:active-session`. This prevents administrative commands from changing a participant's state while SourceGames owns the match snapshot. SourceGames still controls which commands ordinary participants may execute through its own match allowlist.
