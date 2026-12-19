# Módulos y funciones

SourceCore está dividido en módulos independientes. Puedes mantener solo las funciones que tu servidor necesita.

Abre el panel con `/sourcecore` o consulta los estados con `/sourcecore modules`.

## Resumen

| Módulo | Qué aporta | Consideraciones |
|---|---|---|
| `player-utilities` | Utilidades como curar, alimentar, volar, reparar y estaciones virtuales | Revisa permisos antes de dar acceso general |
| `player-info` | Ping, última conexión, tiempo de juego, jugadores cercanos e información | Algunas consultas de otros jugadores requieren permisos |
| `preferences` | Hora, clima, visibilidad e idioma personal | Cada jugador puede tener preferencias persistentes |
| `afk` | Detección de inactividad y estado AFK | Ajusta el umbral a las reglas de tu comunidad |
| `interactions` | Sentarse en superficies compatibles | Puede desactivarse por mundo |
| `server-utilities` | Información de servidor/mundos, reglas y ayuda | Personaliza los textos donde corresponda |
| `guide` | Guía visual para jugadores | Los botones ejecutan comandos de SourceCore |
| `performance` | Monitor, alertas, diagnóstico y análisis | No reemplaza spark para localizar causas profundas |
| `entity-limiter` | Limita determinadas apariciones de criaturas | Por defecto solo afecta apariciones naturales |
| `item-stacking` | Fusiona objetos compatibles en el suelo | No fusiona objetos especiales o incompatibles |
| `redstone-limiter` | Detecta o limita mecanismos de redstone | Empieza en modo ALERT |
| `block-limiter` | Límites de bloques por chunk/área | Desactivado por defecto; puede implicar trabajo síncrono |
| `cleanup` | Vista previa y limpieza manual de entidades seleccionadas | No es una limpieza automática; confirma solo tras revisar |
| `protection` | Límites de tasa y validaciones de ciertos ítems/perlas | No es anticheat ni inspección de paquetes |

## 1. Utilidades de jugador

Entre las utilidades disponibles están estaciones virtuales (`/craft`, `/anvil`, `/grindstone`, `/loom`, `/stonecutter`, `/cartography`, `/smithing`, `/enchanting`), cofre de ender, sombrero, curación, comida, vuelo, velocidad, modo invulnerable, apagar fuego, reparación y completar pilas.

Ejemplos:

```
/craft
/heal
/feed
/fly
/speed 5
/repair hand
```

Los comandos que alteran el estado de otros jugadores deben protegerse con sus permisos específicos. Consulta [Administración y permisos](ADMINISTRATION.md).

## 2. Información de jugadores

Comandos habituales:

```
/ping
/seen Nombre
/playtime Nombre
/near
/whois Nombre
```

El acceso a información sensible de `/whois`, como IP o ubicación, está separado mediante permisos. No concedas esos permisos a rangos públicos.

## 3. Preferencias personales

Los jugadores pueden abrir `/preferences` y configurar opciones personales permitidas por el administrador. También pueden usar `/ptime`, `/pweather` y `/language` cuando el módulo y los permisos estén disponibles.

Las preferencias personales no cambian la hora o el clima global del mundo para todos los jugadores.

## 4. AFK

El módulo marca a un jugador como AFK tras el periodo de inactividad configurado. Puedes cambiar el umbral, intervalo de comprobación y exclusiones desde `config.yml` o la GUI.

Ejemplo de cinco minutos:

```yaml
afk:
  timeout-seconds: 300
  check-interval-seconds: 5
```

Prueba el detector con movimiento, rotación, chat, inventarios e interacciones antes de decidir las reglas de tu servidor.

## 5. Rendimiento y análisis

El panel de rendimiento muestra muestras de TPS/MSPT, memoria, GC, CPU y actividad de chunks/entidades según los datos disponibles. Los analizadores ayudan a encontrar acumulaciones.

Comandos administrativos:

```
/sourcecore performance
/sourcecore diagnose
/sourcecore entities
/sourcecore chunks
/sourcecore alerts
```

Los diagnósticos son indicios, no una causa demostrada. Para identificar qué plugin o tarea causa lag, utiliza un perfilador como spark cuando esté disponible.

## 6. EntityLimiter

Puede limitar apariciones según categoría, tipo exacto, chunk, radio o mundo. Por defecto solo limita `NATURAL`; no afecta automáticamente a spawners, crianza, huevos, comandos o raids.

Un valor cero puede desactivar un límite concreto o anular una herencia, según la sección. Lee la sección EntityLimiter de [Configuración explicada](CONFIGURATION.md) antes de crear excepciones.

El recuento por radio utiliza chunks que intersectan el área y puede sobrecontar entidades situadas en los bordes. No es un cálculo exacto de distancia por entidad.

## 7. ItemStacking

Fusiona objetos que sean realmente compatibles. Los ítems con metadatos, etiquetas, propietarios o estados especiales se protegen de la fusión. Configura whitelist/blacklist solo después de probar con los objetos personalizados de tu servidor.

## 8. RedstoneLimiter

Tiene dos modos:
- **ALERT:** detecta y avisa; no bloquea la activación por superar el umbral.
- **LIMIT:** aplica el límite y puede cancelar activaciones.

Empieza en ALERT y observa una sesión normal de juego. No actives LIMIT hasta comprobar que no afecta granjas, mecanismos o minijuegos legítimos.

## 9. BlockLimiter

Este módulo está apagado de forma predeterminada. Permite definir límites de materiales por chunk y área, pero sus cache misses pueden inspeccionar varios chunks cargados de forma síncrona. En servidores grandes, actívalo solo si realmente necesitas esa política y mide el impacto.

## 10. Limpieza segura

La limpieza es manual. El flujo recomendado:

1. Ejecuta `/sourcecore cleanup preview`.
2. Lee cuántos objetos y mobs se eliminarían y cuántos quedarían protegidos.
3. Si el resultado no es el esperado, no confirmes.
4. Si es correcto, ejecuta `/sourcecore cleanup confirm` antes de que expire el tiempo.
5. Comprueba el resultado y los registros.

No ejecutes limpiezas durante actividad alta ni en mundos de producción sin probar primero. La vista previa inspecciona entidades cargadas y existe un máximo de candidatos por seguridad.

## 11. Protección

Los límites de tasa ayudan a contener ráfagas excesivas de interacciones, clics de inventario, drops, comandos y colocaciones. También hay validaciones para ciertos casos de ítems y perlas.

SourceCore **no**:
- analiza paquetes de red como un anticheat;
- detecta todos los clientes modificados;
- sustituye un anticheat, un firewall o una protección anti-exploit especializada;
- garantiza protección frente a todos los exploits de Minecraft o de otros plugins.

## Cosméticos unificados

El módulo `cosmetics` ofrece un catálogo GUI con prefijos, tags, colores de nombre/chat, mensajes de entrada/salida, títulos de entrada, glow vanilla, partículas ambientales y estelas básicas de proyectiles. La propiedad y el cosmético equipado se guardan por UUID en SQLite; las compras usan el ledger compartido de SourceCore. Configura el catálogo en `cosmetics.yml`.

`/cosmetics` abre la tienda. `/cosmetics reload` recarga el catálogo para administradores con `sourcecore.cosmetics.admin`.

Con PlaceholderAPI están disponibles `%sourcecore_cosmetics_prefix%`, `%sourcecore_cosmetics_tag%`, `%sourcecore_cosmetics_namecolor%`, `%sourcecore_cosmetics_chatcolor%`, `%sourcecore_cosmetics_joinmsg%`, `%sourcecore_cosmetics_quitmsg%`, `%sourcecore_cosmetics_jointitle%`, `%sourcecore_cosmetics_glow%`, `%sourcecore_cosmetics_particle%` y `%sourcecore_cosmetics_arrowtrail%`.

La importación inicial es de solo lectura sobre los archivos antiguos y conserva los archivos fuente. Los efectos de partículas, estelas de flechas, glow, loadouts y herramientas administrativas avanzadas del catálogo legado siguen pendientes de migración.
