#!/bin/sh
# PRIV-298 DeX spike driver: only adb shell (uid 2000 = the same privilege
# Shizuku gives DisplayService). Requires a Samsung phone with DeX running
# and, for the input/text checks, the DeX keyguard unlocked on the phone.
# Prints PASS / FAIL / INCONCLUSIVE per question; restores the window.
#   ADB_SERIAL=... ./tools/dex-spike.sh [package] [activity]
set -u
ADB=${ADB:-adb}
# ANDROID_SERIAL (not -s) so "$ADB" stays one word in every pipeline.
PKG=${1:-io.github.forkmaintainers.iceraven}
ACT=${2:-io.github.forkmaintainers.iceraven/org.mozilla.fenix.HomeActivity}
DEX_ID=2   # measured on SM-S938B: the WFD display carrying DeX windows
say() { printf '%s\n' "$*"; }
# freeform bounds of $PKG as "l t r b" (empty when none); negative coords allowed.
# Like DexSpike.freeformBounds: scan up to 6 lines after the Task{ line.
bounds() {
    "$ADB" shell dumpsys activity activities 2>/dev/null | awk -v pkg="$PKG" '
        $0 ~ "Task\\{" && index($0, ":" pkg " ") && $0 ~ /mode=freeform/ { n = 6; next }
        n > 0 { if ($0 ~ /mBounds=Rect\(/) { print; exit } n-- }' \
        | sed -n 's/.*mBounds=Rect(\(-*[0-9]*\), \(-*[0-9]*\) - \(-*[0-9]*\), \(-*[0-9]*\)).*/\1 \2 \3 \4/p'
}
taskid() {
    "$ADB" shell dumpsys activity activities 2>/dev/null | grep "Task{" | grep -F ":$PKG " | grep "mode=freeform" | head -1 \
        | sed -n 's/.*#\([0-9]*\).*/\1/p'
}
diff_ge() { # |a-b| >= 20
    d=$(( $1 - $2 )); [ $(( -d )) -ge 20 ] || [ $d -ge 20 ]
}
moved() { diff_ge "$1" "$5" || diff_ge "$2" "$6"; }
resized() {
    diff_ge $(( $3 - $1 )) $(( $7 - $5 )) || diff_ge $(( $4 - $2 )) $(( $8 - $6 ))
}
check() { # name kind(move|resize|both) before after
    name=$1; kind=$2; before=$3; after=$4
    [ -n "$before" ] && [ -n "$after" ] || { say "INCONCLUSIVE $name: no freeform window"; return; }
    ok=false
    case $kind in
        move)   moved $before $after && ok=true ;;
        resize) resized $before $after && ok=true ;;
        both)   moved $before $after && resized $before $after && ok=true ;;
    esac
    $ok && say "PASS $name: $before -> $after" || say "FAIL $name: $before -> $after"
}

say "== launch $ACT on display $DEX_ID =="
"$ADB" shell am start --display $DEX_ID -n "$ACT" >/dev/null 2>&1; sleep 2
B=$(bounds); TID=$(taskid)
ORIG_B=$B
say "initial bounds: ${B:-none} task=${TID:-?}"
[ -n "$B" ] || { say "INCONCLUSIVE: no freeform window on display $DEX_ID (keyguard up?)"; exit 0; }

say "== 1a. cmd activity task resize (resizeTask) =="
"$ADB" shell cmd activity task resize "$TID" 400 100 1400 900 >/dev/null 2>&1; sleep 1
check "resizeTask" both "$B" "$(bounds)"
"$ADB" shell cmd activity task resize "$TID" $B >/dev/null 2>&1; sleep 1

say "== 1b. caption draganddrop (centre top, y=top+5, 800 ms; window first moved to top=100, off the edge) =="
B=$(bounds); [ -n "$B" ] || { say "INCONCLUSIVE 1b: no freeform window"; exit 0; }; set -- $B
# top=0 drag hits maximize/snap (captionBar frame top 31 px); move off-edge first.
"$ADB" shell cmd activity task resize "$TID" $1 100 $3 $(( $4 - $2 + 100 )) >/dev/null 2>&1; sleep 1
B=$(bounds); [ -n "$B" ] || { say "INCONCLUSIVE 1b: window lost after reposition"; exit 0; }; set -- $B
[ $2 -ge 50 ] || { say "INCONCLUSIVE 1b: top=$2 still at edge"; exit 0; }
CY=$(( $2 + 5 )); CX=$(( ($1 + $3) / 2 ))
"$ADB" shell input -d $DEX_ID draganddrop $CX $CY $(( CX - 300 )) $CY 800 >/dev/null 2>&1; sleep 1
check "caption-move" move "$B" "$(bounds)"

say "== 1c. corner drag (bottom-right, inset 6) =="
B=$(bounds); [ -n "$B" ] || { say "INCONCLUSIVE 1c: no freeform window"; exit 0; }; set -- $B
"$ADB" shell input -d $DEX_ID draganddrop $(( $3 - 6 )) $(( $4 - 6 )) $(( $3 - 206 )) $(( $4 - 106 )) 600 >/dev/null 2>&1; sleep 1
check "corner-resize" resize "$B" "$(bounds)"

say "== 2. input -d $DEX_ID tap/text (dispatch, keyguard may block the app) =="
"$ADB" shell input -d $DEX_ID tap 960 540; echo "tap exit:$?"
"$ADB" shell input -d $DEX_ID text 'spik%z123'; echo "text exit:$?"
"$ADB" shell dumpsys input 2>/dev/null | grep -m1 'FocusedDisplayId' || say "INCONCLUSIVE routing"

say "== restore =="
"$ADB" shell cmd activity task resize "$TID" $ORIG_B >/dev/null 2>&1 || true
