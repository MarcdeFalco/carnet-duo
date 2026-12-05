#!/bin/bash
# Lance l'appli dans l'émulateur, simule quelques gestes et prend des captures d'écran.
set -x
mkdir -p shots
adb install -r app/build/outputs/apk/release/app-release.apk
adb logcat -c
adb shell am start -n app.carnetduo/.MainActivity
sleep 10

shot() { adb exec-out screencap -p > "shots/$1.png"; }
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  python3 - "$1" <<'PY' > xy.txt
import re, sys
t = sys.argv[1]
s = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', s):
    n = m.group(0)
    if f'text="{t}"' in n or f'content-desc="{t}"' in n:
        b = list(map(int, re.findall(r'\d+', re.search(r'bounds="([^"]+)"', n).group(1))))
        print((b[0]+b[2])//2, (b[1]+b[3])//2); break
PY
  read x y < xy.txt
  [ -n "$x" ] && adb shell input tap "$x" "$y"
  sleep 2
}

shot 1-bibliotheque-vide
tap_text "+ Nouveau cahier"
shot 2-dialogue-nouveau-cahier
tap_text "Titre"
adb shell input text "Suites%snumeriques"
sleep 1
tap_text "Créer"
sleep 4
shot 3-cahier-vide

# Écriture au stylet (événements de type stylet)
W=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | cut -dx -f1)
H=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | cut -dx -f2)
for i in 0 1 2 3; do
  y=$((H/4 + i*H/14))
  adb shell input stylus swipe $((W/6)) $y $((W/2)) $((y+20)) 400
  adb shell input stylus swipe $((W/2)) $((y+20)) $((W/2 + W/8)) $((y-10)) 300
done
sleep 2
shot 4-cahier-ecriture

# Annuler avec le bouton
tap_text "↶"
sleep 1
shot 5-apres-annuler

adb logcat -d > shots/logcat.txt
grep -E "FATAL EXCEPTION|AndroidRuntime" -A 30 shots/logcat.txt > shots/crash.txt || echo "aucun plantage" > shots/crash.txt
