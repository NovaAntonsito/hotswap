# HotSwap MOD

Prende, apaga, agrega y actualiza mods sin cerrar el juego. Minecraft 1.21.1, NeoForge 21.1, Java 21, solo en mundos de un jugador.

**Sirve sobre todo para mods de lógica y recursos, como los que uno está programando.** Los mods populares casi siempre necesitan reinicio (ver Límites).

## Qué hace

- Muestra todos los mods con su estado: activo, apagado o necesita reinicio, y cuáles se pueden cambiar ahora.
- Prende, apaga y recarga los que se puede, sin salir del mundo.
- Avisa cuando aparece o cambia un jar en `mods`, y no lo carga hasta que lo pidas.
- Revisa cada jar antes de tocarlo. Si algo no se puede aplicar entero, no cambia nada y dice por qué.
- Si la recarga falla, vuelve a la versión anterior y lo comprueba.
- Con un mundo abierto, ofrece antes una copia en `backups`.
- Carga los mods desde una copia temporal, para no bloquear el jar en Windows.

## Uso

1. Poné `relevo-neoforge-1.21.1-<versión>.jar` en `mods`.
2. Abrí la lista con F7, o con el botón Relevo del menú principal o de pausa.
3. Elegí un mod y usá Prender, Apagar o Recargar.

## Límites

Necesita reinicio un mod que tenga alguna de estas cosas:

- mixins, access transformers o coremods;
- bloques, ítems, entidades u otro contenido registrado;
- mensajes de red propios o eventos que solo ocurren al iniciar;
- otros jars adentro, servicios, o un cargador distinto de javafml (por ejemplo, Kotlin);
- datos de generación de mundo;
- trabajo en segundo plano, o complementos que otro mod busca al iniciar (como los de JEI);
- otro mod que lo use, aunque sea como dependencia opcional.

Además:

- Un mod apagado vuelve a prenderse al reiniciar: su jar sigue en `mods`.
- No funciona en servidores ni con el mundo abierto en LAN.
- La versión con la que arrancó el juego queda en memoria hasta reiniciar. Las cargadas por Relevo se liberan.
- Un mod que cambie el juego por un camino que Relevo no conoce (por ejemplo, reflexión) puede dejar algo atrás.
- Falta probarlo en Windows. Forge todavía no está.

## Qué hicimos

1. **Viabilidad.** Probamos dentro del juego qué se puede recargar en caliente, con la JVM normal y con JetBrains Runtime. Elegimos la JVM normal: no hay que instalar nada.
2. **Primera versión para NeoForge.** Lo que está descrito arriba, con pruebas automáticas.
3. **NovaQoL.** Entero necesita reinicio, por su entidad y sus mensajes de red: Relevo lo rechazó 20 veces sin cambiar nada. Una versión recortada a 3 de sus 7 módulos se recargó 20 veces sin eventos duplicados ni versiones viejas en memoria.
4. **Modpack popular.** 79 mods de Modrinth y sus dependencias (JEI, Create, Sodium, Iris, Jade, Waystones, Cobblemon y más).
   - Ninguno se puede cambiar en caliente: 62 de los 79 usan mixins y el resto tiene otros motivos de la lista.
   - Relevo los rechazó a todos sin mover nada.
   - Un mod de prueba sí se prendió, apagó y actualizó con el pack puesto, y JEI siguió sus recetas sin perder ítems.
   - Ese mod se recargó 20 veces seguidas dentro del pack (unos 32 segundos cada una): sin eventos duplicados, con una sola versión en memoria y los mismos ítems en JEI.
   - Un recuento aparte de 200 mods de Modrinth, leyendo solo sus jars, da que al menos 186 necesitan reinicio.

## Código

| Carpeta | Qué tiene |
|---|---|
| `src/core` | Decisiones y seguridad. Java puro, sin Minecraft ni loader |
| `src/game` | Pantallas, copia del mundo y recarga de recursos. Solo Minecraft |
| `src/neoforge` | Lo propio de NeoForge. Forge irá al lado |
| `src/test` | Pruebas de `core` |
| `src/ingame` | Pruebas dentro del juego |

## Pruebas

```
gradle build
gradle ingameJars
src/ingame/all.sh <java> <carpeta con novaqol.jar, novaqol1.jar y novaqol2.jar>
```

Las pruebas del juego necesitan Linux con `xvfb-run` y usan carpetas `run-*` propias, nunca un `.minecraft`.
`novaqol.jar` es NovaQoL entero. `novaqol1.jar` y `novaqol2.jar` son dos versiones con solo regla, reposición y puente.

Para probar un pack: `PACK=<carpeta con los jars> HEAP=6G src/ingame/run.sh pack <java>`, y `pack-soak` para 20 recargas seguidas.

## Gracias

A [DearIrene](https://modrinth.com/mod/irenehotwire), creadora de **Hotwire** para Fabric, por la idea de cambiar mods con el juego abierto.

Relevo es un proyecto aparte, escrito desde cero para NeoForge. No usa código, textos ni imágenes de Hotwire, y DearIrene no participa en él.

## Licencia

MIT, ver `LICENSE`.
