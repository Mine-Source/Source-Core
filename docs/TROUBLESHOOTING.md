# Solución de problemas

Esta guía prioriza conservar datos y recuperar el servidor sin realizar cambios destructivos.

## 1. SourceCore no aparece al iniciar

1. Confirma que el archivo JAR está dentro de `plugins/`.
2. Comprueba que descargaste el JAR de Release/artefacto, no el ZIP del código fuente.
3. Confirma Paper, Spigot o Purpur 1.21.11 y Java 21.
4. Revisa la consola desde el inicio; busca el primer error relacionado con SourceCore.
5. Comprueba que no hay dos JAR de SourceCore instalados.

No intentes solucionarlo usando `/reload`.

## 2. Error de versión o API

SourceCore está probado automáticamente en Paper, Spigot y Purpur 1.21.11. Folia y Bukkit puro no están soportados. Reproduce el problema primero en una instalación limpia de la implementación afectada y conserva el log completo.

## 3. El comando no existe

- Comprueba que el módulo correspondiente está activo.
- Revisa el permiso del jugador.
- Ejecuta `/sourcecore help`.
- Si otro plugin ocupa el mismo comando, prueba el namespace, por ejemplo `/sourcecore:help`.
- Revisa si el comando depende de un módulo que se ha desactivado.

## 4. No puedo abrir una GUI o un botón no responde

- Comprueba que estás usando un cliente compatible y que no hay errores de consola.
- Prueba sin plugins que modifiquen inventarios, menús o eventos.
- Verifica que el jugador tiene el permiso requerido.
- Repite con una cuenta de prueba y en un servidor aislado.
- No presupongas que un elemento decorativo es un botón funcional.

Si el problema ocurre solo con otro plugin instalado, registra el nombre y versión de ambos y los pasos exactos.

## 5. Error al recargar configuración

1. No repitas el comando muchas veces.
2. Revisa la consola para identificar el archivo y la línea del YAML.
3. Comprueba indentación, dos puntos, comillas y nombres de materiales.
4. Restaura la copia de seguridad del archivo afectado o vuelve a los valores por defecto.
5. Ejecuta la recarga una vez y comprueba el diagnóstico.

Si el error afecta a `storage.yml`, reinicia el servidor después de restaurarlo.

## 6. No se guardan preferencias o aparece un error SQLite

- No elimines `data.db`.
- Detén el servidor antes de copiar la base de datos.
- Conserva una copia del archivo original y de la consola.
- Comprueba que el usuario del proceso del servidor tiene permisos de lectura/escritura en `plugins/SourceCore/`.
- Revisa que `storage.yml` apunta a un archivo dentro de la carpeta de SourceCore.
- No uses enlaces simbólicos para redirigir la base o su carpeta a otra ubicación.
- No cambies la configuración SQLite con el servidor activo: requiere reinicio.

Si la base parece dañada, conserva el original y trabaja sobre una copia. No la sobrescribas con una base vacía.

## 7. Alertas de TPS/MSPT o memoria

Una alerta no identifica por sí sola la causa. Sigue este orden:

1. Ejecuta `/sourcecore performance`.
2. Ejecuta `/sourcecore diagnose`.
3. Revisa `/sourcecore entities` y `/sourcecore chunks` si hay acumulaciones.
4. Si spark está instalado, utiliza su perfilador para identificar tareas o plugins costosos.
5. Cambia una sola cosa y compara el mismo tipo de carga.

No reduzcas límites al azar ni elimines entidades de producción para intentar mejorar el rendimiento.

## 8. EntityLimiter parece contar de más o no limitar

- Espera a que el tracker termine de inicializarse.
- Recuerda que el radio se calcula de forma conservadora por chunks; puede incluir chunks que solo intersectan el círculo.
- Revisa el motivo de aparición: por defecto solo se limita `NATURAL`.
- Comprueba límites por categoría, tipo exacto, mundo y exenciones.
- Un valor cero explícito puede anular un límite heredado; una clave ausente hereda el valor correspondiente.

No uses los recuentos iniciales del tracker como referencia definitiva mientras se está poblando.

## 9. RedstoneLimiter está avisando

En modo `ALERT` solo avisa. Revisa qué mecanismo genera el aviso, en qué mundo y si el comportamiento es legítimo. No cambies a `LIMIT` hasta probar granjas y circuitos reales en un mundo de pruebas.

## 10. BlockLimiter causa trabajo adicional

BlockLimiter está apagado por defecto por una razón: los cache misses pueden inspeccionar snapshots de chunks cargados en el hilo principal. Si notas picos:

1. Desactiva el módulo.
2. Deja `per-area.radius-chunks: 0`.
3. Reinicia o recarga según el cambio.
4. Compara MSPT en condiciones equivalentes.
5. Solo vuelve a activarlo si la política de límites es necesaria y el impacto medido es aceptable.

## 11. Limpieza eliminó menos de lo esperado

Safe Cleanup protege deliberadamente objetos especiales, recursos valiosos y entidades cercanas a jugadores, además de otros casos. La vista previa muestra candidatos y protegidos. Si supera el máximo seguro, divide el alcance en lugar de intentar forzar la operación.

La limpieza no es automática. No confirmes una vista previa cuyo resultado no entiendas.

## 12. Qué información incluir al reportar un error

Abre un issue en el repositorio e incluye:

- Versión exacta de SourceCore.
- Implementación del servidor (Paper, Spigot o Purpur), versión y Java.
- Sistema operativo y arquitectura (por ejemplo, Linux x86_64 o ARM64).
- Lista de plugins y versiones relacionadas.
- Mensaje completo del error de consola, con stack trace.
- Comando o acción ejecutada.
- Pasos numerados para reproducirlo.
- Resultado esperado y resultado observado.
- Configuración relevante, ocultando datos privados.

No publiques IPs de jugadores, tokens, contraseñas, archivos de base de datos ni información privada.

## 13. Recuperación segura de emergencia

Si SourceCore impide que el servidor arranque:

1. Detén el servidor.
2. Haz copia de la carpeta `plugins/SourceCore/` y conserva los logs.
3. Retira temporalmente el JAR de SourceCore de `plugins/`.
4. Inicia el servidor para recuperar el servicio.
5. Diagnostica el problema en un entorno de pruebas con la copia.
6. No borres la base de datos ni los mundos como método de solución.

Retirar el JAR desactiva las funciones del plugin, pero no debería ser necesario borrar sus datos para recuperar el servidor.
