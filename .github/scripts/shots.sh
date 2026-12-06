#!/bin/bash
# Lance l'appli dans l'émulateur, simule quelques gestes et prend des captures d'écran.
set -x
mkdir -p shots
adb shell settings put global hide_error_dialogs 1
sleep 30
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
# Trait ondulé au stylet : x0 y0 largeur amplitude
wave() {
  python3 - "$@" <<'PY' > cmds.txt
import math, sys
x0, y0, w, a = map(float, sys.argv[1:5])
pts = [(x0 + w*i/30, y0 + a*math.sin(i*0.9) - a*0.5*abs(math.sin(i*0.35))) for i in range(31)]
out = [f"input stylus motionevent DOWN {int(pts[0][0])} {int(pts[0][1])}"]
out += [f"input stylus motionevent MOVE {int(x)} {int(y)}" for x, y in pts[1:]]
out += [f"input stylus motionevent UP {int(pts[-1][0])} {int(pts[-1][1])}"]
print("; ".join(out))
PY
  adb shell "$(cat cmds.txt)"
}

shot 1-bibliotheque-vide

# Ouvrir un PDF depuis le stockage (comme « Ouvrir avec Carnet Duo »)
adb push .github/scripts/exemple.pdf /sdcard/Download/cours.pdf
adb shell content call --method scan_volume --uri content://media --arg external_primary || true
sleep 3
ID=$(adb shell content query --uri content://media/external/file --projection _id --where "_display_name=\'cours.pdf\'" | grep -o '_id=[0-9]*' | head -1 | cut -d= -f2)
echo "id=$ID"
if [ -n "$ID" ]; then
  adb shell am start -a android.intent.action.VIEW -t application/pdf -d "content://media/external/file/$ID" --grant-read-uri-permission -n app.carnetduo/.MainActivity
else
  tap_text "+ Nouveau cahier"
fi
sleep 4
shot 2-dialogue-nouveau-cahier
tap_text "Wait"
tap_text "Créer"
sleep 6
shot 3-cahier-ouvert

W=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | cut -dx -f1)
H=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | cut -dx -f2)

# Écriture dans les notes (moitié droite)
for i in 0 1 2 3; do wave $((W*58/100)) $((H*30/100 + i*H*6/100)) $((W*25/100)) 14; done
# Surligneur sur le PDF (moitié gauche)
tap_text "▬"
adb shell input stylus swipe $((W*5/100)) $((H*26/100)) $((W*35/100)) $((H*26/100)) 600
tap_text "✎"
sleep 2
shot 4-ecriture-et-surlignage

# Capture d'une zone du PDF vers les notes
tap_text "⬚"
adb shell input stylus swipe $((W*3/100)) $((H*20/100)) $((W*45/100)) $((H*33/100)) 800
sleep 4
shot 5-capture-collee

# Contrôle de position : un trait horizontal épais doit apparaître exactement là où le stylet est passé
tap_text "✎"
X1=$((W*62/100)); X2=$((W*74/100)); Y=$((H*80/100))
adb shell input stylus swipe $X1 $Y $X2 $Y 500
sleep 2
shot 5b-controle-position
python3 -m pip install -q pillow >/dev/null 2>&1
python3 - shots/5b-controle-position.png $(( (X1+X2)/2 )) $Y <<'PY' > shots/position-check.txt
import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("L"); x, y = int(sys.argv[2]), int(sys.argv[3])
dark = [dy for dy in range(-12, 13) if im.getpixel((x, y + dy)) < 110]
print("OK : trait sous le stylet" if dark else "ECHEC : rien de sombre sous le stylet", "| pixels sombres aux décalages", dark)
PY
cat shots/position-check.txt

# Formes : un cercle tracé à main levée puis maintenu (reconnaissance)
tap_text "✎"
python3 - $((W*80/100)) $((H*60/100)) $((W*6/100)) <<'PY' > cmds.txt
import math, sys
cx, cy, r = map(float, sys.argv[1:4])
pts = [(cx + r*math.cos(t/24*6.2832)*1.05, cy + r*math.sin(t/24*6.2832)*0.9) for t in range(26)]
out = [f"input stylus motionevent DOWN {int(pts[0][0])} {int(pts[0][1])}"]
out += [f"input stylus motionevent MOVE {int(x)} {int(y)}" for x, y in pts[1:]]
out += ["sleep 1.5", f"input stylus motionevent UP {int(pts[-1][0])} {int(pts[-1][1])}"]
print("; ".join(out))
PY
adb shell "$(cat cmds.txt)"
sleep 1
# Outil formes : flèche (forme par défaut)
tap_text "→ ▾"
adb shell input stylus swipe $((W*58/100)) $((H*75/100)) $((W*72/100)) $((H*68/100)) 500
sleep 1
# Ressort
tap_text "→ ▾"
tap_text "⌇   Ressort"
adb shell input stylus swipe $((W*58/100)) $((H*85/100)) $((W*76/100)) $((H*85/100)) 500
sleep 2
shot 6-formes

# Gomme par zone : coupe verticale à travers les vagues et le ressort
tap_text "⌫ ▾"
adb shell input stylus swipe $((W*68/100)) $((H*26/100)) $((W*68/100)) $((H*90/100)) 900
sleep 1
# Lasso autour du cercle puis Dupliquer
tap_text "✥ Sélection"
python3 - $((W*80/100)) $((H*60/100)) $((W*10/100)) <<'PY' > cmds.txt
import math, sys
cx, cy, r = map(float, sys.argv[1:4])
pts = [(cx + r*math.cos(t/20*6.2832), cy + r*math.sin(t/20*6.2832)) for t in range(21)]
out = [f"input stylus motionevent DOWN {int(pts[0][0])} {int(pts[0][1])}"]
out += [f"input stylus motionevent MOVE {int(x)} {int(y)}" for x, y in pts[1:]]
out += [f"input stylus motionevent UP {int(pts[-1][0])} {int(pts[-1][1])}"]
print("; ".join(out))
PY
adb shell "$(cat cmds.txt)"
sleep 2
shot 6c-gomme-zone-et-lasso
tap_text "Dupliquer"
sleep 1
adb shell "input stylus motionevent DOWN $((W*82/100)) $((H*62/100)); input stylus motionevent MOVE $((W*75/100)) $((H*68/100)); input stylus motionevent MOVE $((W*68/100)) $((H*74/100)); input stylus motionevent UP $((W*68/100)) $((H*74/100))"
sleep 2
shot 6d-duplique-deplace
tap_text "✕ Retour au crayon"
tap_text "✕"
tap_text "✕ Retour au crayon"

# Surligneur maintenu : doit devenir un trait droit horizontal
tap_text "▬"
adb shell "input stylus motionevent DOWN $((W*5/100)) $((H*45/100)); input stylus motionevent MOVE $((W*12/100)) $((H*45/100+6)); input stylus motionevent MOVE $((W*20/100)) $((H*45/100-5)); input stylus motionevent MOVE $((W*30/100)) $((H*45/100+4)); input stylus motionevent MOVE $((W*38/100)) $((H*45/100+2)); sleep 1.5; input stylus motionevent UP $((W*38/100)) $((H*45/100+2))"
sleep 2
shot 6b-surligneur-droit

# Automate
# Faire défiler les notes jusqu'à une page vierge (au doigt)
adb shell input swipe $((W*75/100)) $((H*85/100)) $((W*75/100)) $((H*20/100)) 900
sleep 1
adb shell input swipe $((W*75/100)) $((H*85/100)) $((W*75/100)) $((H*20/100)) 900
sleep 2
drag() { adb shell "input stylus motionevent DOWN $1 $2; input stylus motionevent MOVE $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); input stylus motionevent MOVE $3 $4; input stylus motionevent UP $3 $4"; sleep 1; }
ptap() { adb shell "input stylus motionevent DOWN $1 $2; input stylus motionevent UP $1 $2"; sleep 1; }
tap_text "⊚ ▾"
tap_text "⊚ ▾"
tap_text "    ◎   Automate"
AX=$((W*60/100)); AY=$((H*30/100)); BX=$((W*75/100)); BY=$((H*30/100)); CX=$((W*67/100)); CY=$((H*45/100)); DX=$((W*90/100))
ptap $AX $AY; ptap $BX $BY; ptap $CX $CY
drag $AX $AY $BX $BY
drag $BX $BY $CX $CY
drag $CX $CY $AX $AY
adb shell "input stylus motionevent DOWN $CX $CY; input stylus motionevent MOVE $((CX+60)) $((CY+90)); input stylus motionevent MOVE $((CX+10)) $((CY+130)); input stylus motionevent MOVE $((CX-60)) $((CY+90)); input stylus motionevent MOVE $CX $CY; input stylus motionevent UP $CX $CY"
sleep 1
drag $BX $BY $DX $BY
ptap $AX $AY
tap_text "→ Initial"
ptap $DX $BY
tap_text "◎ Final"
shot 7a-automate-selection
tap_text "✎"
for X in $AX $BX $CX $DX; do Y=$AY; [ $X = $CX ] && Y=$CY; wave $((X-15)) $Y 30 8; sleep 0.5; done
sleep 2
shot 7-automate

# Arbre
tap_text "◎ ▾"
tap_text "◎ ▾"
tap_text "    ⋔   Arbre"
RX=$((W*75/100)); RY=$((H*62/100))
ptap $RX $RY
drag $RX $RY $((W*60/100)) $((H*74/100))
drag $RX $RY $((W*77/100)) $((H*76/100))
drag $RX $RY $((W*92/100)) $((H*73/100))
drag $((W*60/100)) $((H*74/100)) $((W*58/100)) $((H*88/100))
ptap $RX $RY
tap_text "Disposer en arbre"
sleep 2
shot 8-arbre

# Graphe de fonction
tap_text "f(x)"
sleep 2
adb shell input keyevent KEYCODE_MOVE_END
adb shell input keyevent KEYCODE_ENTER
adb shell input text "x^2/4-2"
sleep 1
shot 10a-dialogue-fonction
adb shell input keyevent KEYCODE_BACK
sleep 1
tap_text "Tracer"
sleep 2
shot 10-graphe-fonction
# Sticker : lasso autour du graphe, enregistrement, bibliothèque
python3 - $((W*77/100)) $((H*36/100)) $((W*17/100)) <<'PY' > cmds.txt
import math, sys
cx, cy, r = map(float, sys.argv[1:4])
pts = [(cx + r*math.cos(t/24*6.2832), cy + r*0.75*math.sin(t/24*6.2832)) for t in range(25)]
out = [f"input stylus motionevent DOWN {int(pts[0][0])} {int(pts[0][1])}"]
out += [f"input stylus motionevent MOVE {int(x)} {int(y)}" for x, y in pts[1:]]
out += [f"input stylus motionevent UP {int(pts[-1][0])} {int(pts[-1][1])}"]
print("; ".join(out))
PY
tap_text "✕"
adb shell "$(cat cmds.txt)"
sleep 2
shot 10b-lasso-graphe
tap_text "★ Sticker"
sleep 1
adb shell input text "Parabole"
tap_text "OK"
sleep 1
tap_text "★"
sleep 2
shot 12-stickers
adb shell input keyevent KEYCODE_BACK
sleep 1
tap_text "⋯"
tap_text "    Formes et graphes façon main levée"
sleep 2
shot 11-main-levee

# Mode encre électronique : tracé simple, palette de gris
tap_text "⋯"
tap_text "    Mode encre électronique (liseuse Boox…)"
tap_text "✎"
for i in 0 1; do wave $((W*58/100)) $((H*80/100 + i*H*6/100)) $((W*25/100)) 14; sleep 1; done
tap_text "▬"
adb shell input stylus swipe $((W*56/100)) $((H*80/100)) $((W*85/100)) $((H*80/100)) 600
sleep 2
shot 9-mode-encre

adb logcat -d > shots/logcat.txt
grep -E "FATAL EXCEPTION" -A 40 shots/logcat.txt > shots/crash.txt || echo "aucun plantage" > shots/crash.txt
