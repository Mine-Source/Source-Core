# SourceCore

**Utilidades modulares, protección básica y herramientas de rendimiento para servidores Paper, Spigot y Purpur.**

SourceCore reúne funciones esenciales para administrar un servidor sin convertir el plugin en un paquete que intente reemplazar todos los plugins especializados. Puedes activar solo los módulos que necesitas y administrar la mayoría de ajustes desde menús dentro del juego.

<details>
<summary>Estado de preproducción — leer antes de instalar</summary>

La rama de preproducción prepara **SourceCore 1.0.8**. El PR de preproducción todavía no está integrado en `main` ni publicado como Release.

La ejecución [CI #49315410384](https://github.com/Mine-Source/Source-Core/actions/runs/49315410384), sobre el HEAD exacto `2ea2d0b3cf756f354f6a37512142f2d0bb9542b1`, aprobó los **10/10 jobs**: compilación Java 21, **60 pruebas JUnit (0 fallos)**, auditoría de compilación de API Spigot, validación YAML y traducciones ES/EN, verificación de integridad del JAR, Paper smoke y las seis combinaciones de Paper, Spigot y Purpur 1.21.11 en x86_64 y ARM64. Los smoke tests de integración en servidores temporales pasaron con dos clientes simulados, verificando privacidad de mensajes, permisos, menús y preferencias persistidas tras reconexión. El artefacto `SourceCore-1.0.8` fue generado y verificado. No se publicó ninguna release. Estas pruebas no sustituyen la aceptación con jugadores reales ni una prueba prolongada de carga.

**No se han completado pruebas de aceptación con jugadores reales ni benchmarks comparativos de rendimiento.** Antes de producción, instala en un servidor de pruebas y completa el [plan de validación manual](PREPRODUCTION-TEST-PLAN.md).

</details>

## Documentación para administradores

La guía principal está organizada por tareas. No necesitas leer el código ni conocer Java para seguirla.

| Guía | Qué encontrarás |
|---|---|
| [Instalación y primera puesta en marcha](docs/INSTALLATION.md) | Requisitos, descarga, instalación, asistente y actualización |
| [Configuración explicada](docs/CONFIGURATION.md) | Todos los archivos YAML principales, opciones y ejemplos |
| [Módulos y funciones](docs/MODULES.md) | Qué hace cada módulo, cuándo usarlo y precauciones |
| [Administración diaria](docs/ADMINISTRATION.md) | Comandos, permisos, idiomas, respaldos y mantenimiento |
| [Solución de problemas](docs/TROUBLESHOOTING.md) | Diagnóstico y recuperación segura |
| [Índice de documentación](docs/README.md) | Todas las guías y referencias |

## Funciones principales

- **Utilidades de jugador:** estaciones virtuales, curación, vuelo, reparación y herramientas comunes.
- **Información y preferencias:** ping, tiempo de juego, jugadores cercanos, idioma y ajustes personales.
- **AFK e interacciones:** detección de inactividad y sentarse en superficies compatibles.
- **Herramientas administrativas:** panel de configuración, guía, información de mundos y servidor.
- **SourcePerformance:** monitor, alertas, diagnóstico y análisis de entidades/chunks.
- **Limitadores:** entidades, fusión de objetos, redstone y bloques (este último desactivado por defecto).
- **Protección básica:** límites de tasa y validaciones de casos concretos.
- **Persistencia:** SQLite integrado, sin requerir un servidor de base de datos externo.

SourceCore no es un anticheat, no sustituye herramientas especializadas y no promete eliminar el lag automáticamente. Los diagnósticos ayudan a investigar; las causas deben confirmarse con mediciones y perfiles reales.

## Compatibilidad

- **Servidores compatibles probados en CI:** Paper, Spigot y Purpur 1.21.11 (Java 21).
- **Java:** 21.
- **PlaceholderAPI:** opcional.
- **spark:** opcional y recomendado para perfilar problemas.
- **SQLite:** incluido en el plugin.
- **Folia y Bukkit puro:** no están soportados ni incluidos en la matriz de compatibilidad.

## Inicio rápido

1. Descarga el JAR desde [Releases](https://github.com/Mine-Source/Source-Core/releases) cuando la versión esté publicada.
2. Detén el servidor y copia el JAR a `plugins/`.
3. Inicia Paper, Spigot o Purpur y revisa la consola.
4. Ejecuta `/sourcecore setup` con una cuenta administradora.
5. Abre `/sourcecore`, revisa módulos y diagnóstico.
6. Completa las pruebas de [preproducción](PREPRODUCTION-TEST-PLAN.md) antes de abrir el servidor a jugadores.

No uses `/reload` para instalar o actualizar el plugin. Haz siempre una copia de seguridad antes de cambiar configuraciones o actualizar.

## Proyecto

- [Repositorio](https://github.com/Mine-Source/Source-Core)
- [Issues y reportes](https://github.com/Mine-Source/Source-Core/issues)
- [Releases](https://github.com/Mine-Source/Source-Core/releases)
- [README en inglés](README.en.md)
- [Plan de validación](PREPRODUCTION-TEST-PLAN.md)

