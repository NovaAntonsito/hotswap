#!/bin/bash
# Usage: run.sh <scenario> <java> [folder with novaqol.jar, novaqol1.jar and novaqol2.jar]
# With PROD=<folder>, uses an installed NeoForge (its arguments in jvm.txt and game.txt) and not the development one.
# With LOADER=forge, tests the Forge build, which needs PROD (Forge's arguments and main.txt) and, for remote, PROD/server.
# Needs `gradle ingameJars` first. Plays in run-<scenario>$PART, a folder of its own; touches no .minecraft.
set -e
cd "$(dirname "$0")/../.."; ROOT=$PWD; S=$1; J=$2; NOVA=$3
LOADER=${LOADER:-neoforge}; B=build; R=$ROOT/run-$S$PART; [ $LOADER = forge ] && { B=forge/build; R=$ROOT/run-forge-$S; }
rm -rf "$R"; mkdir -p "$R/mods"; JARS=$R/jars; mkdir "$JARS"
cp $B/ingame/*.jar "$JARS/"; [ -n "$NOVA" ] && cp "$NOVA"/*.jar "$JARS/"
cp $B/libs/hotswap-*.jar "$JARS/hotswaptest.jar" "$R/mods/"; rm "$JARS/hotswaptest.jar"
cp "$JARS/sample1.jar" "$R/mods/sample.jar"
LANG_CODE=en_us
case $S in
  refusals) cp "$JARS"/{content,network,thread}.jar "$R/mods/"; for j in novaqol capability; do [ -f "$JARS/$j.jar" ] && cp "$JARS/$j.jar" "$R/mods/"; done;;
  shots) cp "$JARS/content.jar" "$R/mods/"; [ -f "$JARS/novaqol.jar" ] && cp "$JARS/novaqol.jar" "$R/mods/"; LANG_CODE=es_ar;;
  pack|pack-soak) cp "$PACK"/*.jar "$R/mods/"; LANG_CODE=es_ar # PACK=<folder with the mods to try>
    [ -d "$PACK/../config" ] && cp -r "$PACK/../config" "$R/";;
  download) LANG_CODE=es_ar; [ -n "$OLD" ] && cp "$OLD"/*.jar "$R/mods/";; # OLD=<folder with an old version of a mod of Modrinth>. Needs the network
  mixins*) mkdir "$R/config"; echo experimental-mixins=true > "$R/config/hotswap.properties"
    [ $S = mixins-startup ] && cp "$JARS/mixed1.jar" "$R/mods/mixed.jar"; [ $S = mixins-shots ] && LANG_CODE=es_ar
    [ -n "$REAL" ] && ln -s "$REAL"/*.jar "$JARS/";; # mixins-real: REAL=<folder with the jars>, NAMES=<a+b,c>, DONE=<file with what was already tried>
  soak-novaqol) cp "$JARS/novaqol1.jar" "$R/mods/novaqol.jar";;
esac
if [ $S = refusals ]; then
  python3 - "$R/mods" $LOADER <<'P'
import sys,zipfile
forge=sys.argv[2]=='forge'
def mod(id,extra=''):
    with zipfile.ZipFile(f'{sys.argv[1]}/{id}.jar','w') as z:
        z.writestr('META-INF/mods.toml' if forge else 'META-INF/neoforge.mods.toml',f'modLoader="{"lowcodefml" if forge else "javafml"}"\nloaderVersion="[{1 if forge else 4},)"\nlicense="x"\n[[mods]]\nmodId="{id}"\nversion="1"\ndisplayName="{id}"\n{extra}')
        if forge: z.writestr('pack.mcmeta','{"pack":{"description":"","pack_format":34}}')
mod('base'); mod('user','[[dependencies.user]]\nmodId="base"\n'+('mandatory=false' if forge else 'type="optional"')+'\nversionRange="[1,)"\nordering="NONE"\nside="BOTH"\n')
P
fi
printf 'lang:%s\nonboardAccessibility:false\npauseOnLostFocus:false\ntutorialStep:none\nrenderDistance:3\nsimulationDistance:5\nsoundCategory_master:0.0\nmaxFps:30\nskipMultiplayerWarning:true\n' $LANG_CODE > "$R/options.txt"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
M=$ROOT/build/moddev
if [ $S = remote ]; then
  V=$ROOT/run-remote-server; rm -rf "$V"; mkdir -p "$V/mods"; cp $B/libs/hotswap-*.jar "$V/mods/"
  echo 'eula=true' > "$V/eula.txt"; printf 'online-mode=false\nserver-port=25598\nserver-ip=127.0.0.1\nlevel-type=minecraft\\:flat\n' > "$V/server.properties"
  mkfifo "$V/in"
  SERVER=(@"$M/serverRunClasspath.txt" @"$M/serverRunVmArgs.txt" net.neoforged.devlaunch.Main @"$M/serverRunProgramArgs.txt")
  [ $LOADER = forge ] && { ln -s "$PROD"/server/{libraries,*-shim.jar} "$V/"; SERVER=(@"$(cd "$PROD/server"; echo libraries/net/minecraftforge/forge/*/unix_args.txt)"); }
  (cd "$V"; tail -f /dev/null --pid=$$ | timeout 300 "$J" -Xmx1500M "${SERVER[@]}" --nogui > log.txt 2>&1) &
  for i in $(seq 90); do grep -q 'Done (' "$V/log.txt" 2>/dev/null && break; sleep 1; done
fi
if [ -n "$PROD" ]; then
  LAUNCH=(@"$PROD/jvm.txt")
  PROGRAM=($(cat "$PROD/main.txt" 2>/dev/null || echo cpw.mods.bootstraplauncher.BootstrapLauncher) $(cat "$PROD/game.txt") --version $LOADER --gameDir "$R" --username Dev --accessToken 0
    --assetsDir "$(sed -n 's/^assets_root=//p' "$M/minecraft_assets.properties")" --assetIndex 17)
else
  LAUNCH=(@"$M/clientRunClasspath.txt" @"$M/clientRunVmArgs.txt")
  PROGRAM=(net.neoforged.devlaunch.Main @"$M/clientRunProgramArgs.txt")
fi
cd "$R"
timeout ${LIMIT:-560} xvfb-run -a -s '-screen 0 1280x720x24' "$J" -Xmx${HEAP:-3G} -XX:+UseG1GC "${LAUNCH[@]}" \
  $NET -Dhotswaptest.scenario=$S -Dhotswaptest.jars="$JARS" ${NAMES:+-Dhotswaptest.names="$NAMES"} ${DONE:+-Dhotswaptest.done="$DONE"} ${DUMP:+-Dhotswaptest.dump="$DUMP"} "${PROGRAM[@]}" --width ${WIDE:-1280} --height ${TALL:-720} > log.txt 2>&1 || true
[ $S = title ] && { grep -q '^key_key.sample.go:key.keyboard.j' options.txt && echo 'ok   the key of a mod left off is saved' || echo 'FAIL the key of a mod left off is saved'; } >> results.txt
[ $S = remote ] && { grep -qi 'hotswap.*exception\|Failed to start' "$V/log.txt" || ! grep -q 'Done (' "$V/log.txt"; } && echo 'FAIL the server starts with HotSwap installed' >> results.txt
echo "== $S"; cat results.txt 2>/dev/null || { echo 'FAIL no results'; tail -30 log.txt; }
