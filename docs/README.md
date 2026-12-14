# SourceCore — Documentación para administradores

Bienvenido a la documentación de SourceCore. Está escrita para quien administra un servidor y necesita instalar, configurar, mantener y diagnosticar el plugin sin tener que leer el código.

> **Estado del producto:** SourceCore está en preparación de preproducción. La compilación y las comprobaciones automatizadas no sustituyen una prueba de aceptación en un servidor real con jugadores. Antes de usarlo en producción, instala la versión candidata en un servidor de pruebas y completa [la lista de validación](../PREPRODUCTION-TEST-PLAN.md).

## Empieza aquí

1. [Instalación y primera puesta en marcha](INSTALLATION.md) — requisitos, descarga, instalación, primer arranque y asistente.
2. [Configuración explicada](CONFIGURATION.md) — archivos, ajustes, ejemplos seguros y cuándo reiniciar.
3. [Módulos y funciones](MODULES.md) — qué hace cada módulo, cuándo activarlo y sus límites.
4. [Administración diaria](ADMINISTRATION.md) — comandos, permisos, copias de seguridad, idiomas y operación.
5. [Solución de problemas](TROUBLESHOOTING.md) — errores habituales, diagnóstico y recuperación.

## Documentos complementarios

- [README principal](../README.md): resumen del proyecto y acceso rápido.
- [README en inglés](../README.en.md).
- [Plan de validación de preproducción](../PREPRODUCTION-TEST-PLAN.md): pruebas manuales que debe ejecutar el administrador.
- [Configuración predeterminada](../src/main/resources/): referencia exacta de los archivos que se distribuyen con el plugin.

## Una regla importante

**No copies configuraciones de otra versión sin revisar sus diferencias.** Haz una copia de seguridad antes de editar archivos. Si una opción también está disponible en la GUI, utiliza primero la GUI: valida los valores y crea una copia de seguridad automáticamente.

## Alcance y compatibilidad

- Plataformas cubiertas por CI: **Paper, Spigot y Purpur 1.21.11** (Java 21). Paper/Purpur se prueban en x86_64 y ARM64; Spigot cuenta con integración de runtime en x86_64.
- Java: **21**.
- PlaceholderAPI: opcional, para placeholders.
- spark: opcional, recomendado para perfilar problemas de rendimiento.
- Almacenamiento integrado: SQLite; no requiere instalar un servidor SQL externo.
- Folia y Bukkit puro no están soportados. Las pruebas con clientes simulados no equivalen a aceptación con jugadores reales.
- SourceCore no es un anticheat ni reemplaza un sistema especializado de protección contra exploits.

Si encuentras una diferencia entre esta guía y el comportamiento de la versión instalada, registra la versión exacta, el mensaje de consola y los pasos para reproducirla antes de cambiar más ajustes.
