# Instalación y primera puesta en marcha

## 1. Antes de instalar

Comprueba estos requisitos:

| Requisito | Recomendación |
|---|---|
| Servidor | Paper, Spigot o Purpur 1.21.11 |
| Java | Java 21 |
| Acceso | Consola del servidor y carpeta `plugins/` |
| Almacenamiento | Espacio libre y permisos de escritura en `plugins/SourceCore/` |
| Complementos opcionales | PlaceholderAPI y spark |

La matriz automatizada de SourceCore cubre Paper y Purpur 1.21.11 en x86_64 y ARM64, además de integración de runtime en Spigot 1.21.11 x86_64. Folia y Bukkit puro no están soportados. La validación automatizada no sustituye pruebas de aceptación con jugadores reales.

## 2. Descarga el archivo correcto

1. Abre la sección [Releases](https://github.com/Mine-Source/Source-Core/releases).
2. Descarga el JAR adjunto a la versión que vayas a instalar.
3. No descargues el código fuente ZIP pensando que es el plugin.
4. Conserva el nombre y el archivo original para poder identificar la versión.

Si estás probando una versión candidata que todavía no tiene Release, descarga el artefacto de la ejecución de GitHub Actions indicada por el equipo. Los artefactos de Actions caducan; no son sustitutos permanentes de una Release.

## 3. Haz una copia de seguridad

Antes de instalar o actualizar:

- Detén el servidor correctamente.
- Copia la carpeta completa `plugins/SourceCore/`, si ya existe.
- Conserva también una copia de seguridad del mundo y de los datos del servidor.
- No copies `data.db` mientras el servidor está escribiendo en ella.

## 4. Instala

1. Detén el servidor.
2. Copia `SourceCore-x.y.z.jar` a `plugins/`.
3. Si vas a actualizar, retira el JAR anterior para evitar dos copias del mismo plugin.
4. Inicia el servidor normalmente.
5. Revisa la consola desde el inicio hasta que termine la carga.

No utilices `/reload` de Bukkit ni herramientas de recarga en caliente para instalar o actualizar SourceCore. Reinicia el servidor.

## 5. Comprueba que se generaron los archivos

En el primer arranque se crea `plugins/SourceCore/`. La estructura incluye:

```text
plugins/SourceCore/
├── config.yml
├── modules.yml
├── menus.yml
├── performance.yml
├── limits.yml
├── storage.yml
├── data.db
├── lang/
│   ├── es_ES.yml
│   └── en_US.yml
└── backups/
```

Los archivos pueden aparecer según el proceso de inicialización y la versión. No crees manualmente archivos vacíos si no aparecen: revisa primero la consola.

## 6. Ejecuta el asistente

Entra con una cuenta que tenga permiso administrativo y ejecuta:

```
/sourcecore setup
```

El asistente permite seleccionar idioma, tipo de servidor, módulos, perfil de rendimiento, protecciones y opciones visuales. Revisa el resumen antes de pulsar **Finalizar**.

Consejos:

- Si no sabes qué perfil elegir, empieza por **General-purpose**.
- No actives BlockLimiter sin una razón concreta y sin medir su impacto.
- Mantén RedstoneLimiter en **ALERT** hasta comprobar sus avisos en tu mundo de pruebas.
- No cambies muchos límites a la vez: modifica una categoría, prueba y registra el resultado.

Puedes volver a abrir el asistente con el mismo comando.

## 7. Revisa el panel

Ejecuta:

```
/sourcecore
/sourcecore info
/sourcecore modules
/sourcecore diagnose
```

Comprueba que los módulos esperados aparecen activos y que no hay errores de configuración. Algunas métricas necesitan unos segundos para recopilar muestras.

## 8. Actualización segura

Para actualizar:

1. Lee las notas de la versión nueva.
2. Haz copia de seguridad de `plugins/SourceCore/` con el servidor detenido.
3. Detén el servidor.
4. Sustituye el JAR anterior por el nuevo.
5. Inicia y revisa la consola.
6. Ejecuta `/sourcecore info` y `/sourcecore diagnose`.
7. Prueba comandos, menús, preferencias y módulos esenciales antes de abrir el servidor a todos.

No borres `data.db` para resolver un error de actualización. Esa base contiene datos persistentes. Si la base de datos falla, conserva una copia y revisa [Solución de problemas](TROUBLESHOOTING.md).

## 9. Antes de abrir el servidor a jugadores

Completa el [plan de validación manual](../PREPRODUCTION-TEST-PLAN.md). La prueba automatizada de arranque no comprueba todos los comandos, permisos, menús ni interacciones con otros plugins. Mantén un entorno de pruebas separado del servidor principal.
