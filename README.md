# HotSwap MOD

## ⚠ Advertencia

> **El código y la interfaz de este mod fueron generados con IA.**
>
> Estoy en contra de usar IA en el trabajo creativo de los mods, como el arte, las animaciones y las texturas. Para mí, la IA es una muy buena herramienta, pero **solo para código**.
>
> Creé este mod porque vi la necesidad de una herramienta que ayude a jugadores y creadores a depurar mods y acelerar su desarrollo.
>
> Si prefieres no apoyar este mod, está bien. Puedes apoyar este otro proyecto: [Hotwire](https://modrinth.com/mod/irenehotwire).

## ⚠ Disclaimer

> **This mod's code and interface were generated with AI.**
>
> I'm against using AI for the creative side of modding, such as art, animations, and textures. To me, AI is a very good tool, but **only for code**.
>
> I created this mod because I saw the need for a tool that helps players and creators debug mods and speed up their development.
>
> If you'd rather not support this mod, that's fine. You can support this other project instead: [Hotwire](https://modrinth.com/mod/irenehotwire).

## Resumen

Prende, apaga, agrega y actualiza mods sin cerrar el juego. Minecraft 1.21.1, Java 21, NeoForge 21.1 o Forge 52.1.22 en adelante, solo en mundos de un jugador.

**Sirve sobre todo para mods de lógica y recursos, como los que uno está programando.** Los mods populares casi siempre necesitan reinicio (ver Límites).

## Qué hace

- Muestra todos los mods con su estado: activo, apagado o necesita reinicio, y cuáles se pueden cambiar ahora.
- Prende, apaga y recarga los que se puede, sin salir del mundo.
- Explica por qué un mod pide reinicio y guarda un registro de cada cambio de la sesión.
- Avisa cuando aparece o cambia un jar en `mods`, y no lo carga hasta que lo pidas.
- Revisa cada jar antes de tocarlo. Si algo no se puede aplicar entero, no cambia nada y dice por qué.
- Si la recarga falla, vuelve a la versión anterior y lo comprueba.
- Con un mundo abierto, ofrece antes una copia en `backups`.
- Busca, instala y actualiza mods de [Modrinth](https://modrinth.com), con las dependencias que piden. Los de CurseForge se bajan desde su página, que se abre con un botón.
- Carga los mods desde una copia temporal, para no bloquear el jar en Windows.

## Uso

1. Poné en `mods` el jar de tu loader: `hotswap-neoforge-1.21.1-<versión>.jar` o `hotswap-forge-1.21.1-<versión>.jar`.
2. Abrí la lista con F7, o con el botón de la lupa con engranajes, al lado de Mods en el menú principal o de pausa.
3. Usá los botones de cada tarjeta. En las pestañas están los jars sin cargar y el registro.

## Descargas

1. Abrí HotSwap y andá a la pestaña Buscar.
2. Elegí un mod y apretá Instalar. Antes de bajar nada, muestra todo lo que va a descargar.
3. En Novedades están las versiones nuevas de los mods que ya tenés.

- Cada archivo se compara con el hash que publica Modrinth. Si no coincide, se borra.
- Si el mod no se puede cargar en el momento, queda en `mods` y funciona al reiniciar.
- La versión reemplazada se guarda un mes en `.hotswap/replaced`. Si su jar está bloqueado, el cambio se hace al cerrar el juego.
- Para saber qué tenés instalado, manda a Modrinth los hashes de los jars de `mods`, solo cuando abrís esa pantalla.

## Modo experimental: mods con mixins

Solo en NeoForge y apagado de fábrica. Agrega, recarga y apaga mods con mixins, access transformers, otros jars adentro, servicios o mensajes de red.

1. Abrí HotSwap, tocá Experimental y activalo.
2. Reiniciá el juego una vez. El modo solo se activa o desactiva al arrancar.
3. Cambiá el mod desde la lista, como cualquier otro. Con un mundo abierto, HotSwap ofrece copiarlo, lo guarda y lo cierra antes de seguir.

- Todos los cambios entran juntos o no entra ninguno. Después comprueba clase por clase que el juego tiene lo que corresponde.
- Al apagar un mod, las clases del juego vuelven exactamente a como estaban.
- **Un mod aceptado igual puede cerrar el juego más tarde.** Hacé copias de tus mundos.
- No cambia un mod que ya tenía sus mixins cuando arrancó el juego. Para probar uno que estás programando, arrancá sin él y agregalo desde HotSwap: desde ahí se puede recargar.
- Dos mods agregados así no pueden cambiar la misma clase del juego a la vez. HotSwap lo descubre con el mundo ya cerrado, y deja todo como estaba.
- Los demás límites siguen igual: bloques, ítems, generación de mundo, coremods o trabajo en segundo plano piden reinicio.
- Usa un agente de Java que HotSwap se agrega a sí mismo al arrancar. Si tu Java no lo permite, el juego arranca normal y la pantalla lo dice.

Probado de a uno con 76 descargas reales de Modrinth, en Linux: cargar desde el menú, jugar unos segundos en un mundo y apagar.

| Resultado | Mods |
|---|---|
| Se cargaron y se apagaron bien, entre ellos Jade, Mouse Tweaks, ImmediatelyFast, Dynamic FPS, Chat Heads y Controlling | 37 |
| HotSwap los rechazó sin tocar nada, casi siempre por trabajo en segundo plano | 32 |
| Fallaron al entrar y todo volvió a como estaba, entre ellos Lithium | 7 |
| Cerraron el juego | 0 |

## Límites

Necesita reinicio un mod que tenga alguna de estas cosas:

- mixins, access transformers o coremods (ver Modo experimental);
- bloques, ítems, entidades u otro contenido registrado;
- mensajes de red propios o eventos que solo ocurren al iniciar;
- otros jars adentro, servicios, o un cargador distinto del de Java (por ejemplo, Kotlin);
- datos de generación de mundo;
- trabajo en segundo plano, o complementos que otro mod busca al iniciar (como los de JEI);
- otro mod que lo use, aunque sea como dependencia opcional.

Además:

- Un mod apagado vuelve a prenderse al reiniciar: su jar sigue en `mods`.
- No funciona en servidores ni con el mundo abierto en LAN.
- La versión con la que arrancó el juego queda en memoria hasta reiniciar. Las cargadas por HotSwap se liberan.
- Un mod que cambie el juego por un camino que HotSwap no conoce (por ejemplo, reflexión) puede dejar algo atrás.
- En Forge, un mod sin `pack.mcmeta` no carga sus texturas ni textos, tampoco al reiniciar. HotSwap lo detecta y no lo deja prendido.
- Falta probarlo en Windows.

## Preguntas frecuentes

| Pregunta | Respuesta |
|---|---|
| **¿De dónde surge este mod?** | Estoy aprendiendo a hacer mods de Minecraft y necesitaba una herramienta mejor para depurarlos. |
| **¿La interfaz fue hecha con IA?** | Sí. |
| **¿Por qué usaste IA?** | Porque este mod es casi todo código: no incluye modelos, y su única imagen es el ícono del botón, también hecho con IA. La interfaz también la hice con IA porque quería que se viera bien. |
| **¿Con qué mods fue probado?** | En NeoForge, con un pack de 80 archivos de Modrinth, entre ellos Create, JEI, Sodium, Iris, Lithium, Jade, Waystones, Cobblemon, Farmer's Delight, Biomes O' Plenty, Supplementaries, Sophisticated Backpacks, JourneyMap, Simple Voice Chat y FancyMenu. En Forge, con otro de 37, entre ellos JEI, JourneyMap, Waystones, Biomes O' Plenty, Xaero's Minimap, Simple Voice Chat, GeckoLib y FancyMenu. El juego funciona con todos juntos, pero ninguno se puede cambiar sin reiniciar: HotSwap lo avisa y no los toca. El modo experimental de NeoForge se probó aparte con 76 descargas (ver esa sección). Los cambios en caliente se probaron con mods de prueba en los dos loaders y, en NeoForge, con una versión recortada de Nova QoL. Todo se probó en Linux; falta Windows. |
| **¿Puede causar problemas con otros mods?** | Es posible. Si te pasa, [abre un issue](https://github.com/NovaAntonsito/hotswap/issues) con el archivo `logs/latest.log` y te diré si el error viene de HotSwap o del otro mod. |
| **¿Puede romper mi mundo?** | HotSwap no deja apagar ni recargar mods con bloques, ítems o entidades. Además, con un mundo abierto te ofrece una copia antes de cada cambio: guarda el mundo, lo comprime en un `.zip` en la carpeta `backups` y comprueba que se pueda abrir. Si la copia falla, no cambia nada. Para volver atrás, cierra el mundo, saca su carpeta de `saves` y descomprime ahí la copia. Ningún método es infalible, así que conviene aceptarla siempre. |

## FAQ

| Question | Answer |
|---|---|
| **Where does this mod come from?** | I'm learning to make Minecraft mods and needed a better tool to debug them. |
| **Was the interface made with AI?** | Yes. |
| **Why did you use AI?** | Because this mod is almost all code: it has no models, and its only image is the button icon, also made with AI. I also made the interface with AI because I wanted it to look good. |
| **Which mods was it tested with?** | On NeoForge, a pack of 80 files from Modrinth, including Create, JEI, Sodium, Iris, Lithium, Jade, Waystones, Cobblemon, Farmer's Delight, Biomes O' Plenty, Supplementaries, Sophisticated Backpacks, JourneyMap, Simple Voice Chat and FancyMenu. On Forge, another one of 37, including JEI, JourneyMap, Waystones, Biomes O' Plenty, Xaero's Minimap, Simple Voice Chat, GeckoLib and FancyMenu. The game runs with all of them together, but none can be changed without a restart: HotSwap says so and leaves them alone. NeoForge's experimental mode, off by default, was tested separately with 76 downloads: 37 mods with or without mixins could be added and turned off live, 32 were refused, 7 failed and were undone, and none crashed the game. Live changes were tested with sample mods on both loaders and, on NeoForge, with a cut-down version of Nova QoL. Everything was tested on Linux; Windows is still pending. |
| **Can it cause problems with other mods?** | It's possible. If it happens, [open an issue](https://github.com/NovaAntonsito/hotswap/issues) with your `logs/latest.log` file and I'll tell you whether the error comes from HotSwap or from the other mod. |
| **Can it break my world?** | HotSwap won't turn off or reload mods with blocks, items or entities. With a world open, it also offers a copy before each change: it saves the world, compresses it into a `.zip` in the `backups` folder and checks that it can be opened. If the copy fails, nothing is changed. To go back, close the world, move its folder out of `saves` and unzip the copy there. No method is foolproof, so it's best to always accept it. |

## Código

| Carpeta | Qué tiene |
|---|---|
| `src/core` | Decisiones y seguridad. Java puro, sin Minecraft ni loader |
| `src/game` | Pantallas, copia del mundo y recarga de recursos. Solo Minecraft |
| `src/neoforge` | Lo propio de NeoForge. En `graft`, el modo experimental |
| `src/agent` | El agente de Java del modo experimental |
| `src/forge` | Lo propio de Forge. Se compila desde la carpeta `forge` |
| `src/test` | Pruebas de `core` |
| `src/ingame` | Pruebas dentro del juego |

## Pruebas

```
gradle build
gradle ingameJars
src/ingame/all.sh <java> <carpeta con novaqol.jar, novaqol1.jar y novaqol2.jar>
```

`gradle build` deja el jar de NeoForge en `build/libs` y el de Forge en `forge/build/libs`.

Las pruebas del juego necesitan Linux con `xvfb-run` y usan carpetas `run-*` propias, nunca un `.minecraft`.
`novaqol.jar` es NovaQoL entero. `novaqol1.jar` y `novaqol2.jar` son dos versiones con solo regla, reposición y puente.

Para Forge: `LOADER=forge PROD=<carpeta> src/ingame/all.sh <java> ""`. `PROD` es un Forge instalado aparte, con sus argumentos en `jvm.txt`, `main.txt` y `game.txt`, y un servidor en `server`.

`src/ingame/run.sh download <java>` prueba las descargas con el Modrinth real. `OLD=<carpeta>` trae una versión vieja de un mod, para actualizarla.

El modo experimental se prueba con `mixins`, `mixins-startup` y `mixins-shots`. Para mods reales: `REAL=<carpeta con los jars> NAMES=<a+b,c> DONE=<archivo de resultados> src/ingame/run.sh mixins-real <java>`.

Para probar un pack: `PACK=<carpeta con los jars> HEAP=6G src/ingame/run.sh pack <java>`, y `pack-soak` para 20 recargas seguidas.

## Gracias

A [DearIrene](https://modrinth.com/mod/irenehotwire), creadora de **Hotwire** para Fabric, por la idea de cambiar mods con el juego abierto.

HotSwap es un proyecto aparte, escrito desde cero para NeoForge y Forge. No usa código, textos ni imágenes de Hotwire, y DearIrene no participa en él.

## Licencia

MIT, ver `LICENSE`. La letra de las pantallas es [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), con licencia OFL.
