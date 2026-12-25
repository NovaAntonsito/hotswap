# Relevo

Prende, apaga, agrega y actualiza mods sin cerrar el juego. Minecraft 1.21.1, NeoForge 21.1, Java 21, solo en mundos de un jugador.

## Uso

1. Poné `relevo-neoforge-1.21.1-0.1.0.jar` en `mods`.
2. Abrí la lista con F7, o con el botón Relevo del menú principal o de pausa.
3. Si agregás o cambiás un jar en `mods` con el juego abierto, sale un aviso y el jar aparece arriba en la lista. No se carga hasta que lo pidas.

Con un mundo abierto, cada cambio ofrece antes una copia en `backups`.

## Límites

- Un mod apagado vuelve a prenderse al reiniciar: su jar sigue en `mods`.
- Piden reinicio los mods con bloques, ítems, entidades u otro contenido registrado, mensajes de red, mixins, access transformers, coremods, jars adentro, datos de generación de mundo, servicios o trabajo en segundo plano.
- Tampoco se toca un mod que otro usa, aunque sea como dependencia opcional.
- La versión con la que arrancó el juego queda en memoria hasta reiniciar. Las cargadas por Relevo se liberan.
- Un mod que cambie el juego por un camino que Relevo no conoce (por ejemplo, reflexión) puede dejar algo atrás.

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
