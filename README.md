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
- Busca, instala y actualiza mods de [Modrinth](https://modrinth.com), con las dependencias que piden. Los de CurseForge se bajan desde su página, que se abre con un botón.
- Carga los mods desde una copia temporal, para no bloquear el jar en Windows.

## Uso

1. Poné `relevo-neoforge-1.21.1-<versión>.jar` en `mods`.
2. Abrí la lista con F7, o con el botón HotSwap del menú principal o de pausa.
3. Elegí un mod y usá Prender, Apagar o Recargar.

## Descargas

1. Apretá Buscar mods en el menú principal o de pausa.
2. Elegí un mod y apretá Instalar. Antes de bajar nada, muestra todo lo que va a descargar.
3. En Novedades están las versiones nuevas de los mods que ya tenés.

- Cada archivo se compara con el hash que publica Modrinth. Si no coincide, se borra.
- Si el mod no se puede cargar en el momento, queda en `mods` y funciona al reiniciar.
- La versión reemplazada se guarda un mes en `.relevo/replaced`. Si su jar está bloqueado, el cambio se hace al cerrar el juego.
- Para saber qué tenés instalado, manda a Modrinth los hashes de los jars de `mods`, solo cuando abrís esa pantalla.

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
- La versión con la que arrancó el juego queda en memoria hasta reiniciar. Las cargadas por HotSwap se liberan.
- Un mod que cambie el juego por un camino que HotSwap no conoce (por ejemplo, reflexión) puede dejar algo atrás.
- Falta probarlo en Windows. Forge todavía no está.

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

`src/ingame/run.sh download <java>` prueba las descargas con el Modrinth real. `OLD=<carpeta>` trae una versión vieja de un mod, para actualizarla.

Para probar un pack: `PACK=<carpeta con los jars> HEAP=6G src/ingame/run.sh pack <java>`, y `pack-soak` para 20 recargas seguidas.

## Gracias

A [DearIrene](https://modrinth.com/mod/irenehotwire), creadora de **Hotwire** para Fabric, por la idea de cambiar mods con el juego abierto.

HotSwap es un proyecto aparte, escrito desde cero para NeoForge. No usa código, textos ni imágenes de Hotwire, y DearIrene no participa en él.

## Licencia

MIT, ver `LICENSE`.
