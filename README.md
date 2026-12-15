# SourceCore

**Utilidades modulares, protección básica y herramientas de rendimiento para servidores Paper, Spigot y Purpur.**

SourceCore reúne funciones esenciales para administrar un servidor sin convertir el plugin en un paquete que intente reemplazar todos los plugins especializados. Puedes activar solo los módulos que necesitas y administrar la mayoría de ajustes desde menús dentro del juego.

<details>
<summary>Estado de la versión — leer antes de instalar</summary>

La versión publicada actualmente es **SourceCore 1.0.9**. La compilación y las pruebas automatizadas de Maven finalizaron correctamente en GitHub Actions para el commit `b32e4d73557d7650216dc8af1f7318cc4993fd38`. El flujo actual verifica además la integridad del JAR, el descriptor del plugin, el controlador SQLite y sus bibliotecas nativas Linux x86_64/ARM64.

**Alcance de validación:** el flujo actual no ejecuta una matriz de arranque en servidores Paper, Spigot y Purpur ni pruebas prolongadas de carga. Por tanto, el éxito de compilación no debe interpretarse como certificación de compatibilidad en ejecución o de rendimiento bajo carga. Consulta el [plan de validación](PREPRODUCTION-TEST-PLAN.md) y realiza una copia de seguridad antes de actualizar un servidor existente.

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

- **Compatibilidad objetivo:** Paper, Spigot y Purpur 1.21.11 (Java 21). El flujo CI actual compila y prueba el proyecto, pero no arranca actualmente las tres implementaciones.
- **Java:** 21.
- **PlaceholderAPI:** opcional.
- **spark:** opcional y recomendado para perfilar problemas.
- **SQLite:** incluido en el plugin.
- **Folia y Bukkit puro:** no están soportados ni incluidos en la matriz de compatibilidad.

## Inicio rápido

1. Descarga el JAR publicado desde [Releases](https://github.com/Mine-Source/Source-Core/releases).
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

