# Plan de validación de preproducción — SourceCore 1.0.9

**Este plan de aceptación manual no está ejecutado.** La ejecución [CI #49315410384](https://github.com/Mine-Source/Source-Core/actions/runs/49315410384), sobre el HEAD exacto `2ea2d0b3cf756f354f6a37512142f2d0bb9542b1`, terminó con **10/10 jobs aprobados**: 60 pruebas JUnit, auditoría de compilación de API Spigot, validación de workflows/YAML y traducciones ES/EN, verificación del artefacto, Paper smoke y las seis combinaciones Paper/Spigot/Purpur 1.21.11 en x86_64 y ARM64. Dos clientes simulados verificaron flujos AFK, privacidad de comandos, permisos, menús y persistencia de preferencias tras reconexión. El artefacto `SourceCore-1.0.8` fue generado y verificado. Esto no sustituye la aceptación con jugadores reales, pruebas prolongadas ni carga de producción.

## 1. Preparación

- [ ] Servidor de pruebas aislado, no el servidor principal.
- [ ] Paper, Spigot o Purpur 1.21.11 y Java 21 confirmados.
- [ ] Repetir la validación en cada implementación compatible que vaya a utilizarse; no extrapolar el resultado de Paper a Spigot o Purpur.
- [ ] Copia de seguridad de `plugins/SourceCore/`, especialmente `data.db`.
- [ ] Registrar plugins, CPU/RAM, jugadores simultáneos, view-distance, simulation-distance y MSPT inicial.
- [ ] Instalar `SourceCore-1.0.9.jar`; arrancar con consola visible.
- [ ] Mantener BlockLimiter apagado hasta su sección de prueba.
- [ ] Preparar dos cuentas; para carga, usar la concurrencia habitual. Spark recomendado.

## 2. Arranque, configuración y ciclo de vida

- [ ] Arranque limpio, sin errores de YAML, SQLite, dependencias ni registro de comandos.
- [ ] Probar `/sourcecore info`, `/sourcecore modules`, `/sourcecore diagnose` y el dashboard.
- [ ] Probar `/sourcecore:help`, paginación, página 0 y comandos clicables; los enlaces deben usar el namespace y no abrir el help de otro plugin.
- [ ] Abrir `/guide`, entrar en cada página y ejecutar sus botones; deben invocar comandos SourceCore namespaced, incluso con EssentialsX u otro plugin instalado.
- [ ] Recorrer `/sourcecore setup`, avanzar y retroceder; el título debe reflejar el paso actual.
- [ ] Verificar que clics previamente cancelados por otros plugins no ejecutan acciones del menú y que una vista de inventario compartida no permite a otro jugador ejecutar acciones ni callbacks de cierre como su propietario.
- [ ] Durante una entrada de texto de GUI, un mensaje cancelado por un filtro/moderación no debe consumirse ni ejecutar el callback; el prompt debe seguir pendiente.
- [ ] Cambiar una opción desde GUI, guardar y verificar persistencia tras reinicio.
- [ ] Corromper un archivo de configuración; debe conservarse como `*.broken-*`, restaurarse desde el JAR y cargar defaults en memoria.
- [ ] Corromper un archivo durante `/sourcecore reload`; debe conservarse/restaurarse, pero la recarga no debe aplicar parcialmente otros archivos.
- [ ] En Linux, reemplazar un YAML o `backups/` por un symlink externo; no debe leerse ni escribirse fuera de `plugins/SourceCore`.
- [ ] Configurar `sqlite.file` dentro de un directorio intermedio que sea symlink externo; SourceCore debe desactivarse antes de crear/escribir fuera de su carpeta.
- [ ] Crear y restaurar una copia de configuración desde GUI.
- [ ] En los editores de límites, clic derecho debe pedir confirmación; cancelar conserva el límite y confirmar lo elimina. Si el guardado falla, la configuración en memoria debe volver al valor del disco.
- [ ] Restaurar `config.yml` y verificar que idioma predeterminado/habilitados se recargan; restaurar `modules.yml` y verificar el estado real de módulos. Si el reload falla, el menú debe advertir que el archivo está restaurado en disco pero la configuración activa no cambió.
- [ ] Restaurar `storage.yml`; el menú y `/sourcecore reload` deben advertir que SQLite no cambia en caliente y que se requiere reiniciar. Tras reiniciar, comprobar la ruta/ajustes seleccionados.
- [ ] Ejecutar `/sourcecore reload` repetidamente: sin listeners, tareas, comandos ni placeholders duplicados.
- [ ] Deshabilitar y habilitar módulos; confirmar limpieza de tareas, listeners y entidades auxiliares.
- [ ] Forzar un fallo de arranque controlado de un módulo; `modules.yml` debe quedar desactivado para ese módulo y no anunciarlo como activo.
- [ ] Recargar rendimiento cambiando el intervalo; el módulo debe seguir activo y conservar el historial de muestras.
- [ ] Apagado normal sin errores ni pérdida de preferencias.

## 3. Utilidades de jugador

- [ ] Probar `/craft`, `/anvil`, `/grindstone`, `/loom`, `/stonecutter`, `/cartography`, `/smithing` y `/enchanting`.
- [ ] Probar esas estaciones con jugador sin OP que herede `sourcecore.player` y con permisos retirados; no debe faltar ningún nodo ni permitir uso tras revocación.
- [ ] Abrir cada estación sin tener el bloque correspondiente cerca; debe funcionar como menú virtual y no vincularse, dañar ni modificar ningún bloque del mundo.
- [ ] Probar `/enderchest` con y sin `sourcecore.enderchest`; solo debe abrir el cofre propio si el permiso lo concede.
- [ ] Probar `/hat` con mano vacía, pila, casco equipado y Binding Curse; no perder objetos.
- [ ] Probar `/dispose`; solo debe destruir lo depositado voluntariamente.
- [ ] Abrir `/dispose`, depositar objetos y desactivar/recargar `player-utilities`; los objetos deben volver al inventario o al suelo, nunca destruirse por el cierre automático.
- [ ] Con inventario lleno, cancelar `ItemSpawnEvent`; los objetos devueltos/sobrantes deben intentar guardarse en el ender chest y notificarlo. Si ambos inventarios están llenos, debe registrarse un error crítico visible, nunca descartarse silenciosamente.
- [ ] Probar `/heal`, `/feed`, `/ext`, `/god`, `/fly` y `/speed`; comprobar restauración de valores previos al desactivar.
- [ ] Activar `/fly` mientras se cae y mientras se salta/está en suelo; el detector debe usar datos del servidor y no el `isOnGround()` del cliente.
- [ ] Probar `/repair` y `/repair all` con objetos dañados en hotbar, inventario, offhand y armadura configurable.
- [ ] Probar `/more` con pila parcial, completa y anómala por encima del máximo; nunca debe reducir una pila anómala.
- [ ] Verificar permisos, objetivos ajenos y denegaciones.

## 4. Información, preferencias y AFK

- [ ] Probar `/ping`, `/seen`, `/playtime`, `/near`, `/list`, `/compass`, `/depth` y `/whois`.
- [ ] Consultar jugadores online y offline; la consulta no debe bloquear el hilo principal.
- [ ] Ejecutar comandos de objetivo con el nombre del jugador en mayúsculas/minúsculas distintas; debe resolver al jugador online, no mostrar datos offline obsoletos.
- [ ] Cambiar idioma, hora/clima personal, visibilidad, sonidos y notificaciones; salir y entrar para verificar persistencia.
- [ ] AFK: esperar el umbral y comprobar entrada/salida.
- [ ] Probar movimiento sub-bloque, rotación, chat, comandos, inventario, interacción con entidades, animaciones y pesca como actividad.
- [ ] Cancelar un `PlayerMoveEvent` desde otro plugin; ese intento no debe reiniciar el temporizador AFK, ya que el jugador no se desplazó.
- [ ] Escuchar `AfkExitEvent`; debe dispararse también cuando un jugador AFK sale del servidor o cuando se desactiva el módulo.
- [ ] Movimiento sub-bloque, giro, chat, comandos, inventarios, drag, cambio de mano, consumo, pesca, pickup/drop, animaciones e interacciones deben contar como actividad.
- [ ] Repetir clicks en GUI de otros plugins que cancelen eventos; deben contar como actividad.
- [ ] Intentar moverse, interactuar, romper y colocar en una región que cancele eventos; el intento también debe contar como actividad.
- [ ] Teletransportarse entre mundos a las mismas coordenadas; debe reiniciar el temporizador AFK.
- [ ] Confirmar que no hay tareas repetitivas individuales por jugador.

## 5. Interacciones: sentarse

- [ ] Sentarse en escaleras, losas y materiales extra sólidos.
- [ ] Verificar permisos, mundos deshabilitados, distancia, mano vacía y espacio libre sobre el asiento.
- [ ] Al desmontar o romper el asiento, la búsqueda de salida no debe colocar al jugador sobre magma, cactus, fogatas, dripstone ni dentro de fuego, polvo de nieve o portales; no debe cargar chunks ni sacar al jugador del world border.
- [ ] Dos jugadores no deben ocupar el mismo asiento.
- [ ] Ejecutar Safe Cleanup mientras alguien está sentado; el ArmorStand auxiliar de SourceCore debe quedar protegido.
- [ ] Configurar distancia/offset fuera de rango o NaN; se deben limitar a valores seguros y registrar advertencia, sin teletransportes anómalos.
- [ ] Bajarse, romper el bloque, morir, desconectarse, teletransportarse y deshabilitar el módulo.
- [ ] Confirmar que el ArmorStand auxiliar se elimina y el jugador queda en suelo cercano seguro si existe.
- [ ] Repetir en borde de chunk con vecino descargado; no debe forzar su carga.
- [ ] Si no existe posición segura local, no debe teletransportar al jugador a una superficie distante.

## 6. EntityLimiter y tracker

- [ ] Esperar a que termine la población inicial; verificar diagnóstico y comportamiento fail-open mientras el tracker no está completo.
- [ ] Probar límites por mundo, tipo exacto, categoría, chunk y radio (1, 32, 128 y 512 bloques); repetir con pocos y muchos chunks con entidades para recorrer ambas estrategias del índice adaptativo.
- [ ] En límites por mundo, comprobar herencia cuando una clave no está declarada y desactivación explícita con `0`: categoría `0` debe anular el valor global de mundo; tipo exacto `0` debe anular el límite de categoría para ese tipo concreto.
- [ ] Probar mundos deshabilitados, tipos exentos, razones de spawn y teleports entre mundos.
- [ ] Descargar/recargar chunks y comparar contadores.
- [ ] Confirmar que no se cargan chunks descargados para contar.
- [ ] Recordar: el radio es conservador por chunks: incluye cualquier chunk que interseque el círculo. Puede sobrecontar entidades en los bordes, pero evita subestimar chunks cercanos; no es una distancia exacta por entidad.

## 7. ItemStacking

- [ ] Soltar pilas idénticas sobre el suelo y verificar fusión tras edad mínima.
- [ ] Instalar un listener de prueba que cancele `ItemMergeEvent`; SourceCore no debe fusionar esa pareja.
- [ ] Añadir scoreboard tags a un ítem; ItemStacking debe excluirlo aunque el ItemStack sea idéntico.
- [ ] No debe fusionar ítems en el aire, incendiados, con PDC/nombre, pickup delay especial, dueño/lanzador distinto o estados incompatibles.
- [ ] Edades separadas por más de 200 ticks: no fusionar.
- [ ] Edades dentro de 200 ticks: la pila resultante conserva la edad más joven.
- [ ] No fusionar objetos especiales: persistentes, sin envejecimiento, con vida ilimitada, owner asignado o recogida deshabilitada; tampoco fusionar parejas con diferencias de pickup delay, permisos de recogida, salud, gravedad, fuego o estados visuales/físicos. El thrower se compara, pero por sí solo no excluye un objeto normal.
- [ ] Probar whitelist, blacklist, mundos deshabilitados y máximo de cantidad.
- [ ] En chunks densos, el presupuesto de candidatos no debe provocar pérdida de unidades.

## 8. RedstoneLimiter

- [ ] Modo ALERT avisa sin cancelar; modo LIMIT cancela al superar umbral.
- [ ] Probar límites por bloque, chunk y región 3D.
- [ ] Dos materiales/mecanismos distintos en el mismo bloque no deben compartir contadores.
- [ ] Probar regiones superpuestas, exclusiones, límites por mundo y ventanas.
- [ ] Configurar bounds con texto, decimales, valores fuera de `int` y min mayor que max; la región debe ignorarse con advertencia clara. Probar coordenadas negativas válidas.
- [ ] Probar pistones y máximo opcional de bloques movidos.
- [ ] Crear, editar y borrar regiones desde GUI; verificar confirmación.

## 9. BlockLimiter (mantener apagado hasta esta prueba)

- [ ] Activar solo en mundo de pruebas y usar límites bajos.
- [ ] Probar límites por chunk y área, además de overrides por mundo para el límite por chunk (no es un contador global de todos los bloques del mundo).
- [ ] Configurar un límite global para HOPPER y un override `0` para un mundo: debe permitir colocaciones por encima del global en ese mundo; eliminar la clave debe restaurar la herencia global. El límite por área, si está activo, debe seguir aplicándose.
- [ ] Un usuario con bypass puede construir, pero sus bloques siguen contabilizándose.
- [ ] Una colocación cancelada por otro plugin no debe quedar contada.
- [ ] Probar rotura, explosión, fuego, pistones, crecimiento, flujo y cambios ambientales.
- [ ] Con `WATER`, `LAVA` y `POWDER_SNOW` vigilados, probar cubos vaciados/llenados por jugadores y cubos de agua/lava/powder snow colocados por dispensers; deben respetar límites y actualizar el conteo.
- [ ] Verificar que un dropper que expulsa un cubo no se trate como si colocara el fluido; agua en el Nether no debe generar un falso bloqueo.
- [ ] Cambiar materiales vigilados y recargar; caché invalidada y conteo nuevo.
- [ ] Modificar bloques con WorldEdit u otro plugin sin eventos Bukkit; ejecutar `/sourcecore reload` en baja actividad y comprobar recuentos.
- [ ] Medir radio 0, 1, 2 y 3; pueden inspeccionarse hasta 0/9/25/49 chunks cargados sincrónicamente. Al activar cualquier radio mayor que 0 con límites de área, comprobar la advertencia de coste una sola vez por valor configurado y que reload no la repite sin necesidad.
- [ ] Confirmar que vecinos descargados no se cargan ni cuentan.

## 10. Safe Cleanup (solo con objetos prescindibles)

- [ ] Vista previa no elimina nada.
- [ ] Protección por radio funciona para ítems y mobs.
- [ ] Acercar un jugador después de la vista previa; la confirmación debe volver a proteger el ítem/mob.
- [ ] Probar protección de bebés, bosses, domesticados, persistentes, equipados, nombrados, con leash, pasajeros, vehículo, PDC o scoreboard tags.
- [ ] Probar zorros con jugadores de confianza; Safe Cleanup no debe eliminarlos.
- [ ] Probar ítems con cualquier ItemMeta: encantamientos, lore, custom model data, nombre, PDC y duración ilimitada; ninguno debe borrarse.
- [ ] Probar pilas por encima del máximo, ítems con owner, pickup delay positivo, persistencia, `willAge=false`, recogida deshabilitada y objetos no apilables (herramientas, armas, armadura, pociones y libros); Safe Cleanup debe protegerlos incluso tras confirmar.
- [ ] Confirmar que un objeto normal soltado por un jugador (con thrower, pero sin owner ni estado especial) sí puede limpiarse al superar la edad mínima.
- [ ] Verificar que `cleanup.protect-valuable-items` conserva recursos valiosos apilables (diamantes, esmeraldas, lingotes, minerales y fragmentos raros) incluso si la lista personalizada `cleanup.exclude-items` está vacía.
- [ ] En una copia de una configuración antigua sin `cleanup.protect-valuable-items`, confirmar que el valor predeterminado heredado protege esos recursos; desactivar el ajuste solo debe permitirlos si el administrador lo decide expresamente.
- [ ] Cambiar mundo/categoría/estado tras la vista previa; debe revalidarse y omitirse.
- [ ] Desde el comando, solicitar una vista previa válida y luego otra que supere 20.000 candidatos; la segunda debe rechazarse y la confirmación anterior del mismo administrador debe quedar invalidada.
- [ ] Confirmar que solo opera sobre entidades cargadas y por lotes.
- [ ] Nunca probar con objetos valiosos ni en el mundo principal.

## 11. Protection y SQLite

- [ ] Probar rate limits de interacción en bloques y entidades (incluidos armor stands), comandos, inventario (clicks y drags), drops y colocación sin bloquear uso normal.
- [ ] Repetir esas acciones con un plugin de prueba que cancele los eventos antes de HIGHEST; los intentos deben seguir contabilizándose y el límite debe cortar el spam.
- [ ] Probar cooldown y mundos de Ender Pearl, incluidos teleports denegados.
- [ ] Probar pila anómala pequeña: división/detección sin pérdida de unidades.
- [ ] Probar pila anómala superior al presupuesto seguro: detectar sin generar miles de objetos.
- [ ] Repetir en inventario, cursor, armadura, offhand, drop, pickup, drag, swap y login.
- [ ] Cambiar preferencias, desconectarse y entrar; deben persistir.
- [ ] Desconectar un jugador y apagar inmediatamente; el guardado final debe incluir datos offline que sigan en caché.
- [ ] Simular más de 2.048 pre-login concurrentes; el cupo debe reservarse antes de encolar cada consulta SQLite y contar tanto lecturas en vuelo como resultados pendientes. La cola de SQLite no debe recibir miles de cargas excedentes ni aceptar nuevas reservas cuando el servicio está apagándose.
- [ ] Revisar `data.db` y logs; sin errores SQLite ni consultas en el hilo principal.

## 12. GUI, idiomas y PlaceholderAPI

- [ ] Probar menús, submenús, botones, páginas, búsqueda, atrás, cerrar y confirmaciones.
- [ ] Configurar slot fuera de rango y colisión; no debe sobrescribir controles silenciosamente y debe avisar.
- [ ] Override de idioma con nombre pero sin lore: debe volver al texto base completo.
- [ ] Cambiar entre `es_ES` y `en_US`; sin claves visibles ni mezcla de idiomas.
- [ ] En una copia de prueba, dañar el YAML de un idioma incluido; debe conservarse como `.broken-*`, restaurarse el recurso del JAR y seguir disponible el idioma.
- [ ] Añadir un código inexistente o mal formado a `language.enabled` y recargar; no debe aparecer como idioma seleccionable ni desplazar el fallback válido.
- [ ] En una copia de prueba Linux, sustituir `lang` o un archivo de idioma por un symlink externo; SourceCore no debe leer ni escribir fuera del directorio del plugin y debe conservar fallback ES/EN.
- [ ] Sustituir `lang/import` y `lang/export` por symlinks externos; las acciones de importar/exportar deben rechazarse sin modificar el destino externo.
- [ ] Probar editor de idioma, duplicar, exportar, importar, comparar y restaurar idioma incluido.
- [ ] Con PlaceholderAPI, probar placeholders online/offline y lecturas asíncronas desde snapshots.
- [ ] Sin PlaceholderAPI, SourceCore debe seguir arrancando y funcionando.
- [ ] Desde un plugin de prueba, obtener `SourceCoreApi` por ServicesManager y probar setters de sonidos, notificaciones, actionbar, visibilidad e idioma; al desactivar Preferences, los setters deben ser no-op seguros.

## 13. Rendimiento y aceptación
- [ ] Verificar que el JAR contiene las bibliotecas SQLite nativas de Linux `aarch64` y `x86_64` (el flujo CI comprueba su presencia). La CI actual no arranca servidores Spigot/Purpur ni ejecuta la matriz ARM64; validar esos entornos antes de declarar compatibilidad de ejecución.
- [ ] En una copia del servidor, aplicar una recomendación de optimización; comprobar que se crea primero una copia previa exacta y que el archivo cambia solo después.
- [ ] Forzar un fallo de escritura/aplicación; el archivo original debe restaurarse desde la copia previa y esa copia no debe sobrescribirse con el valor nuevo.
- [ ] Abrir la confirmación de una recomendación y cambiar manualmente el valor del archivo antes de confirmar; SourceCore debe detectar que la recomendación quedó obsoleta, rechazarla y no sobrescribir el cambio manual.
- [ ] Con 20 copias previas existentes, aplicar con éxito una recomendación; debe conservarse la nueva copia y depurarse solo el exceso antiguo. Si falla la depuración, el cambio aplicado y la copia nueva deben mantenerse.

- [ ] Medir 10 minutos sin jugadores y 10 minutos con carga habitual.
- [ ] Abrir dashboard/diagnóstico repetidamente; el ranking de hotspots no debe recalcularse en cada muestra.
- [ ] Comparar TPS, MSPT, heap, GC y CPU con línea base; usar Spark para investigar picos.
- [ ] Revisar excepciones, warnings repetidos, tareas huérfanas, permisos y SQLite.
- [ ] Reiniciar y repetir persistencia, módulos, menús y tracker.
- [ ] Confirmar ausencia de cargas forzadas, duplicación/pérdida de objetos y borrados no confirmados.

### Criterios de aprobación

1. Sin excepciones repetibles ni errores SQLite.
2. Sin pérdida, duplicación o borrado inesperado de ítems.
3. Cleanup respeta protecciones en vista previa y ejecución.
4. Contadores correctos tras bypass, cancelaciones, reload y cambios externos documentados.
5. Sin cargas forzadas de chunks.
6. Sin degradación de MSPT atribuible a tareas periódicas de SourceCore bajo carga habitual.
7. Módulos, comandos, permisos, menús e idiomas funcionan.

Registra fecha, build/JAR, implementación (Paper, Spigot o Purpur), versión, Java, plugins, jugadores, pasos, resultado esperado/real, logs y MSPT antes/después. **No marques como aprobada una prueba que solo compiló: debe ejecutarse en el servidor.**


## Protección — pruebas automatizadas de limitación de tasa
- [ ] La ráfaga inicial no supera el límite configurado.
- [ ] La recarga es continua y no permite duplicar la ráfaga en el borde de un segundo.
- [ ] Reducir el límite aplica inmediatamente la nueva capacidad.
- [ ] La alerta de infracción se limita a una por jugador/acción cada 5 segundos, incluso si el jugador alterna acciones permitidas y bloqueadas.
