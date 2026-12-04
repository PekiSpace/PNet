#!/bin/bash
# Scénáře pro PNet a PNet Lite v emulátoru. Výstup: vysledky/<aplikace>/ (screenshoty, videa,
# výpisy obrazovky z uiautomatoru, logcat) a vysledky/report.txt.
# Anonymní panel má FLAG_SECURE – jeho screenshot je prázdný, to je správně.
set +e
ROOT=$(pwd)
OUT="$ROOT/vysledky"
mkdir -p "$OUT"
REPORT="$OUT/report.txt"
: > "$REPORT"

log() { echo "$*" | tee -a "$REPORT"; }

adb wait-for-device
adb shell settings put global window_animation_scale 1
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell input keyevent 82     # odemknout
adb shell wm size | tee -a "$REPORT"

DIR=""
shot() {
    adb exec-out screencap -p > "$DIR/$1.png"
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml "$DIR/$1.xml" >/dev/null 2>&1
}

# střed prvku podle třídy nebo textu ve výpisu uiautomatoru
center() {   # $1 = regulární výraz pro atributy uzlu
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml | tr '>' '\n' | grep -E "$1" | head -1 \
        | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' \
        | awk '{ printf "%d %d", ($1+$3)/2, ($2+$4)/2 }'
}

# střed prvku s přesným textem nebo popisem (bez regulárních výrazů)
center_fixed() {
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml | tr '>' '\n' | grep -F "$1" | head -1 \
        | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' \
        | awk '{ printf "%d %d", ($1+$3)/2, ($2+$4)/2 }'
}

tap_fixed() {
    local xy
    xy=$(center_fixed "$1")
    [ -n "$xy" ] && adb shell input tap $xy
    [ -n "$xy" ]
}

tap_url() {
    local xy
    xy=$(center 'class="android.widget.EditText"')
    if [ -n "$xy" ]; then adb shell input tap $xy; sleep 1; else log "  ! adresní řádek nenalezen"; fi
}

go() {
    tap_url
    adb shell input keyevent 123          # konec textu
    adb shell input keyevent --longpress 67 >/dev/null 2>&1
    for i in $(seq 1 60); do adb shell input keyevent 67; done   # smazat
    adb shell input text "$1"
    adb shell input keyevent 66
}

rec_start() { adb shell screenrecord --time-limit "$2" --bit-rate 4000000 "/sdcard/$1.mp4" & RECPID=$!; sleep 1; }
rec_end() { wait $RECPID 2>/dev/null; sleep 1; adb pull "/sdcard/$1.mp4" "$DIR/$1.mp4" >/dev/null 2>&1; adb shell rm "/sdcard/$1.mp4"; }

alive() { [ -n "$(adb shell pidof "$1" | tr -d '\r')" ]; }

# aktivita navrchu (mCurrentFocus z dumpsys window bývá v emulátoru zastaralé)
focus() { adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | sed 's/^ *//'; }

run_app() {
    local NAME=$1 APK=$2 PKG=$3 ACT=$4 WAIT=$5
    DIR="$OUT/$NAME"
    mkdir -p "$DIR"
    log ""
    log "===== $NAME ($PKG)"
    adb install -r -g "$APK" 2>&1 | tail -1 | tee -a "$REPORT"
    adb logcat -c
    adb logcat -v time > "$DIR/logcat.txt" 2>&1 &
    local LOGPID=$!

    adb shell am start -W -n "$PKG/$ACT" | grep -E "Status|TotalTime" | tee -a "$REPORT"
    sleep "$WAIT"
    shot 01-start
    log "  start: $(focus)"

    go "example.com"
    sleep 10
    shot 02-example

    go "https://cs.wikipedia.org/wiki/Praha"
    sleep 14
    shot 03-wiki

    # Zpět z jiného webu – nahrává se, ať jde vidět případné problikávání
    rec_start zpet1 6
    adb shell input keyevent 4
    rec_end zpet1
    shot 04-zpet1
    alive "$PKG" || log "  ! po 1. Zpět aplikace neběží"

    rec_start zpet2 6
    adb shell input keyevent 4
    rec_end zpet2
    shot 05-zpet2

    adb shell input keyevent 4
    sleep 3
    shot 06-zpet3
    log "  po 3× Zpět: $(focus)"

    adb shell am start -W -n "$PKG/$ACT" >/dev/null
    sleep 5
    shot 07-znovu

    # odkaz z jiné aplikace (VIEW intent), pak Zpět → má se vrátit pryč
    adb shell am start -W -a android.intent.action.VIEW -d "https://example.org" "$PKG" >/dev/null
    sleep 10
    shot 08-intent
    adb shell input keyevent 4
    sleep 3
    shot 09-intent-zpet
    log "  po Zpět z odkazu z jiné aplikace: $(focus)"

    # otočení displeje
    adb shell am start -W -n "$PKG/$ACT" >/dev/null
    sleep 3
    adb shell settings put system user_rotation 1
    adb shell wm user-rotation lock 1 >/dev/null 2>&1
    sleep 5
    shot 10-nasirku
    adb shell settings put system user_rotation 0
    adb shell wm user-rotation lock 0 >/dev/null 2>&1
    sleep 4
    shot 11-nastojato
    alive "$PKG" || log "  ! po otočení aplikace neběží"

    # všechny položky menu (⋮) na otevřené stránce
    adb shell am start -W -n "$PKG/$ACT" >/dev/null
    sleep 2
    go "example.com"
    sleep 8
    mkdir -p "$DIR/menu"
    if tap_fixed 'content-desc="Menu"'; then
        sleep 2
        local SAVEDIR=$DIR
        DIR="$DIR/menu"; shot 00-menu; DIR=$SAVEDIR
        adb exec-out cat /sdcard/ui.xml | tr '>' '\n' | grep -o 'text="[^"]\+"' | sed 's/^text="//; s/"$//' \
            | grep -vxE '[0-9]+|example\.com|PNet|PNet Lite' | head -30 > "$DIR/menu/polozky.txt"
        adb shell input keyevent 4
        sleep 1
        local n=0
        # čtení přes fd 3 – adb shell by jinak spolkl zbytek seznamu ze stdin
        while IFS= read -r ITEM <&3; do
            n=$((n + 1))
            case "$ITEM" in *"Přidat na plochu"*|*"Ukončit"*|*"Vymazat"*) log "  menu: přeskočeno „$ITEM“"; continue ;; esac
            adb shell am start -W -n "$PKG/$ACT" >/dev/null
            sleep 1
            go "example.com"           # položky pro stránku jsou jen na otevřeném webu
            sleep 6
            tap_fixed 'content-desc="Menu"' || { log "  ! menu nejde otevřít"; break; }
            sleep 2
            if tap_fixed "text=\"$ITEM\""; then
                sleep 4
                DIR="$SAVEDIR/menu"; shot "$(printf '%02d' $n)-$(echo "$ITEM" | tr -c 'A-Za-z0-9' '_' | cut -c1-30)"; DIR=$SAVEDIR
                alive "$PKG" || log "  ! po „$ITEM“ aplikace neběží"
                log "  menu „$ITEM“ → $(focus)"
            else
                log "  menu: „$ITEM“ nenalezeno"
            fi
            # zpátky do prohlížeče (jiná obrazovka / dialog / hledání na stránce)
            adb shell input keyevent 4
            sleep 1
            adb shell input keyevent 4
            sleep 1
            for k in 1 2 3; do
                focus | grep -q "$ACT" && break
                adb shell input keyevent 4
                sleep 1
            done
        done 3< "$DIR/menu/polozky.txt"
    else
        log "  ! tlačítko Menu nenalezeno"
    fi

    # náhodné ťukání po dávkách, vždy znovu v aplikaci (bez systémových kláves)
    : > "$DIR/monkey.txt"
    for seed in 1 2 3 4 5 6; do
        adb shell am start -W -n "$PKG/$ACT" >/dev/null
        sleep 2
        adb shell monkey -p "$PKG" -s $seed --throttle 200 --pct-syskeys 0 --pct-appswitch 0 --pct-anyevent 0 -v 250 \
            >> "$DIR/monkey.txt" 2>&1
        alive "$PKG" || log "  ! po monkey (seed $seed) aplikace neběží"
    done
    log "  monkey: $(grep -cE '// CRASH' "$DIR/monkey.txt") pádů, $(grep -cE 'NOT RESPONDING' "$DIR/monkey.txt") zamrznutí"
    shot 12-po-monkey

    sleep 2
    kill $LOGPID 2>/dev/null
    adb shell am force-stop "$PKG"

    # pády a zamrznutí
    local CR
    CR=$(grep -nE "FATAL EXCEPTION|ANR in|Fatal signal|has crashed|GeckoChildProcess.*(crash|died)|Process $PKG.*has died" "$DIR/logcat.txt" | head -20)
    if [ -n "$CR" ]; then log "  ! v logcatu:"; echo "$CR" | sed 's/^/    /' | tee -a "$REPORT"; else log "  logcat: bez pádů"; fi
    grep -E "AndroidRuntime|E/$NAME|W/System.err|E/GeckoView|E/chromium" "$DIR/logcat.txt" | head -200 > "$DIR/chyby.txt"
}

PNET_APK=$(ls app/build/outputs/apk/debug/*.apk | head -1)
LITE_APK=$(ls lite/build/outputs/apk/debug/*.apk | head -1)

run_app pnet "$PNET_APK" cz.peki.pnet.debug cz.peki.web.BrowserActivity 25
run_app lite "$LITE_APK" cz.peki.pnet.lite.debug cz.peki.lite.MainActivity 8

log ""
log "hotovo"
exit 0
