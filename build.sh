#!/bin/sh
# Builds anyautodex.apk with the plain SDK tools (no Gradle), like the other apps here.
#   ./build.sh           build the APK
#   ./build.sh install   build, then adb install -r onto the attached phone and open it
#                        (ANDROID_SERIAL picks the device when several are attached)
#   ./build.sh verify    build, then print the manifest and signing details
#   ./build.sh clean     remove build/ (libs/ stays)
#   ./build.sh test      plain-JVM tests of the Android-free logic (tools/test.sh, no SDK)
#
# A plain adb install is enough for the phone side (the preview) and for the DHU. A real car only
# shows AnyAuto when it is installed as if from Google Play: install anyautodex.apk with UnknownAuto.
#
# Stages: deps (tools/fetch-deps.py) -> manifest merge (Google's manifest merger) ->
# aapt2 compile (app + each AAR) -> aapt2 link (R classes) -> aidl -> javac -> d8 ->
# zip + zipalign + apksigner -> manifest / dex checks.
set -e
cd "$(dirname "$0")"
if [ "$1" = "test" ]; then sh tools/test.sh; exit 0; fi
# JDK and SDK come only from the environment (JAVA_HOME / ANDROID_HOME, or ANDROID_SDK_ROOT):
# no machine-specific defaults, so the same build.sh works on Linux, macOS and CI.
if [ -z "${JAVA_HOME:-}" ] && command -v javac >/dev/null 2>&1; then
    JAVA_HOME=$(dirname "$(dirname "$(command -v javac)")")
fi
if [ -n "${JAVA_HOME:-}" ]; then
    export JAVA_HOME
    export PATH=$JAVA_HOME/bin:$PATH
fi
if ! command -v javac >/dev/null 2>&1 || ! command -v java >/dev/null 2>&1; then
    echo "no JDK found: set JAVA_HOME or put javac/java on PATH" >&2; exit 1
fi
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[ -n "$SDK" ] || { echo "no Android SDK found: set ANDROID_HOME (or ANDROID_SDK_ROOT)" >&2; exit 1; }
BT=$SDK/build-tools/35.0.0
COMPILE_SDK=35
JAR=$SDK/platforms/android-$COMPILE_SDK/android.jar

APP_ID=pl.qbanin.anyautodex
TARGET_SDK=35
# Version: from the exact git tag vX.Y[.Z] on HEAD (CI on a tag push), so the APK in a
# release matches its tag. VERSION_CODE/VERSION_NAME in the environment win over the tag;
# an untagged local build falls back to 29/0.29 below.
VERSION_CODE=${VERSION_CODE:-}
VERSION_NAME=${VERSION_NAME:-}
if [ -z "$VERSION_NAME" ] && command -v git >/dev/null 2>&1; then
    TAG=$(git describe --tags --exact-match --match 'v[0-9]*' 2>/dev/null || true)
    MAJOR=${TAG#v}; MAJOR=${MAJOR%%.*}; REST=${TAG#*.}
    if [ -n "$TAG" ] && [ "$REST" != "$TAG" ]; then
        MINOR=${REST%%.*}; PATCH=${REST#*.}
        HAS_PATCH=0; [ "$PATCH" != "$REST" ] && HAS_PATCH=1
        [ $HAS_PATCH -eq 0 ] && PATCH=0
        case $MAJOR$MINOR$PATCH in
            *[!0-9]*|'') : ;;  # not a plain vX.Y[.Z] tag: keep the fallback below
            *)
                if [ $HAS_PATCH -eq 1 ]; then VERSION_NAME=$MAJOR.$MINOR.$PATCH
                else VERSION_NAME=$MAJOR.$MINOR; fi
                if [ "$MAJOR" -eq 0 ]; then VERSION_CODE=$(( MINOR * 1000 + PATCH ))
                else VERSION_CODE=$(( MAJOR * 1000000 + MINOR * 1000 + PATCH )); fi
                ;;
        esac
    fi
fi
VERSION_CODE=${VERSION_CODE:-29}
VERSION_NAME=${VERSION_NAME:-0.29}
APK=anyautodex.apk

if [ "$1" = "clean" ]; then rm -rf build $APK; echo "removed build/"; exit 0; fi

# ---- 1. libraries: resolve/download only when tools/deps.txt changed or files are missing
python3 -I tools/fetch-deps.py --roots tools/deps.txt --out libs --ensure
python3 -I tools/fetch-deps.py --roots tools/merger-deps.txt --out tools/merger --env jvm --ensure
. libs/deps.env
MERGER_CP=$(. tools/merger/deps.env; echo $LIB_JARS | tr ' ' ':')
LIB_CP=$(echo $LIB_JARS | tr ' ' ':')
if [ "$LIB_MIN_COMPILE_SDK" -gt $COMPILE_SDK ]; then
    echo "a library needs compileSdk $LIB_MIN_COMPILE_SDK, only android-$COMPILE_SDK is installed" >&2
    exit 1
fi
# 29 (Android 10): per-display focus, ActivityOptions.setLaunchDisplayId for other apps' activities
MIN_SDK=$(( LIB_MIN_SDK > 29 ? LIB_MIN_SDK : 29 ))

# build/libres keeps the compiled library resources between builds, and
# build/classes + build/dex keep javac/d8 output; javac.stamp / d8.stamp
# (steps 4-5) decide whether that output can be reused. Everything else
# is rebuilt.
mkdir -p build
find build -mindepth 1 -maxdepth 1 ! -name libres ! -name classes ! -name dex \
    ! -name classes.jar ! -name javac.stamp ! -name d8.stamp -exec rm -rf {} +
mkdir -p build/gen build/classes build/dex build/libres build/javares
hash_files() {
    if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"
    else shasum -a 256 "$@"; fi
}

# ---- 2. manifest: app manifest + every library manifest -> build/AndroidManifest.xml
java -cp "$MERGER_CP" com.android.manifmerger.Merger \
    --main AndroidManifest.xml \
    --libs "$(echo $LIB_MANIFESTS | tr ' ' ':')" \
    --property PACKAGE=$APP_ID \
    --property MIN_SDK_VERSION=$MIN_SDK --property TARGET_SDK_VERSION=$TARGET_SDK \
    --property VERSION_CODE=$VERSION_CODE --property VERSION_NAME=$VERSION_NAME \
    --remove-tools-declarations --log WARNING \
    --out build/AndroidManifest.xml

# ---- 3. resources: compile each AAR's res once (cached), the app's res every time
LINK_RES=""
for d in $LIB_RES_DIRS; do
    flat=build/libres/$(basename "$(dirname "$d")").zip
    [ -f "$flat" ] || { $BT/aapt2 compile --dir "$d" -o "$flat.tmp" && mv "$flat.tmp" "$flat"; }
    LINK_RES="$LINK_RES -R $flat"
done
$BT/aapt2 compile --dir res -o build/res.zip
ASSETS=""
for a in $LIB_ASSETS; do ASSETS="$ASSETS -A $a"; done
$BT/aapt2 link -o build/base.apk -I $JAR --manifest build/AndroidManifest.xml \
    --java build/gen --extra-packages "$LIB_R_PACKAGES" \
    --auto-add-overlay $LINK_RES -R build/res.zip $ASSETS

# ---- 4. AIDL (the Shizuku user-service interface), then compile app + R classes
$BT/aidl -p "$SDK/platforms/android-$COMPILE_SDK/framework.aidl" -I src -o build/gen \
    src/pl/qbanin/anyautodex/IDisplayService.aidl
# Recompile only when a source, the generated R/AIDL code or a classpath
# jar changed (stamp covers file names + contents). A no-op build then
# skips javac entirely; any change falls back to a full recompile, so
# stale class files can never survive a deleted or renamed source.
{
    echo "javac --release 17 -nowarn -Xlint:-deprecation -Xlint:-options -encoding UTF-8"
    find src build/gen -name '*.java' | LC_ALL=C sort | while IFS= read -r f; do hash_files "$f"; done
    hash_files "$JAR" $LIB_JARS
} > build/javac.stamp.new
if cmp -s build/javac.stamp.new build/javac.stamp 2>/dev/null && [ -f build/classes.jar ] && [ -n "$(ls -A build/classes 2>/dev/null)" ]; then
    echo "javac: sources unchanged, reusing build/classes"
else
    rm -rf build/classes && mkdir -p build/classes
    javac --release 17 -nowarn -Xlint:-deprecation -Xlint:-options -encoding UTF-8 \
        -classpath "$JAR:$LIB_CP" -d build/classes $(find src build/gen -name '*.java')
    (cd build/classes && jar cf ../classes.jar .)
fi
mv build/javac.stamp.new build/javac.stamp

# ---- 5. dex: app classes + every library jar
# Keep d8 desugaring on: --no-desugaring saved 450 classes but broke
# rikka.shizuku.Shizuku.<clinit> on the phone (NoSuchMethodError:
# LambdaMetafactory.metafactory) -- the AAR's lambdas relied on the
# desugared synthetic methods. Desugaring is not free, it is correct.
# Reuse build/dex when classes.jar + jars are unchanged (d8 is deterministic).
{
    echo "d8 --release --min-api $MIN_SDK"
    hash_files build/classes.jar "$JAR" $LIB_JARS
} > build/d8.stamp.new
if cmp -s build/d8.stamp.new build/d8.stamp 2>/dev/null && [ -n "$(ls build/dex/classes*.dex 2>/dev/null)" ]; then
    echo "d8: inputs unchanged, reusing build/dex"
else
    rm -rf build/dex && mkdir -p build/dex
    $BT/d8 --release --min-api $MIN_SDK --lib $JAR --output build/dex build/classes.jar $LIB_JARS
fi
mv build/d8.stamp.new build/d8.stamp

# ---- 6. package, align, sign
python3 -I tools/javares.py build/javares $LIB_JARS
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
if [ -n "$(ls -A build/javares)" ]; then (cd build/javares && zip -qr ../unsigned.apk .); fi
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
KEYSTORE_FILE=${KEYSTORE_FILE:-keys/anyauto.keystore}
KEYSTORE_PASS=${KEYSTORE_PASS:-android}
KEY_ALIAS=${KEY_ALIAS:-anyauto}
[ -f "$KEYSTORE_FILE" ] || { mkdir -p "$(dirname "$KEYSTORE_FILE")"; keytool -genkeypair -keystore "$KEYSTORE_FILE" \
    -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=AnyAuto" >/dev/null 2>&1; }
$BT/apksigner -J-enable-native-access=ALL-UNNAMED sign --ks "$KEYSTORE_FILE" \
    --ks-pass pass:"$KEYSTORE_PASS" --ks-key-alias "$KEY_ALIAS" --out $APK build/aligned.apk
rm -f $APK.idsig

# ---- 7. sanity checks: the car service, its permissions and the key classes
$BT/aapt2 dump xmltree --file AndroidManifest.xml $APK > build/manifest.txt
MUST="androidx.car.app.CarAppService androidx.car.app.category.NAVIGATION
      androidx.car.app.NAVIGATION_TEMPLATES androidx.car.app.ACCESS_SURFACE androidx.car.app.minCarApiLevel
      com.google.android.gms.car.application rikka.shizuku.ShizukuProvider
      moe.shizuku.manager.permission.API_V23 pl.qbanin.anyautodex.PreviewActivity"
# no routing: "navigate to" requests stay with Google Maps
MUST_NOT="androidx.car.app.action.NAVIGATE androidx.car.app.category.FEATURE_CLUSTER"
for m in $MUST; do
    grep -q "$m" build/manifest.txt || { echo "missing from the merged manifest: $m" >&2; exit 1; }
done
for m in $MUST_NOT; do
    ! grep -q "$m" build/manifest.txt || { echo "must not be in the merged manifest: $m" >&2; exit 1; }
done
for f in build/dex/classes*.dex; do $BT/dexdump "$f" | LC_ALL=C sed -n 's/^  Class descriptor  : .\(L[^;]*;\).*/\1/p'; done > build/dex-classes.txt
for c in Landroidx/car/app/CarAppService\; Landroidx/car/app/navigation/model/NavigationTemplate\; \
         Lrikka/shizuku/Shizuku\; Lrikka/shizuku/ShizukuProvider\; Lpl/qbanin/anyautodex/R\; \
         Lpl/qbanin/anyautodex/DisplayService\; Lpl/qbanin/anyautodex/IDisplayService\$Stub\; \
         Lpl/qbanin/anyautodex/car/AnyAutoService\; Lpl/qbanin/anyautodex/Touch\; Lkotlin/Unit\;; do
    grep -qxF "$c" build/dex-classes.txt || { echo "missing from dex: $c" >&2; exit 1; }
done
# the Car App Library reads this jar resource at start-up; without it the host shows a black screen
unzip -l $APK | grep -q ' car-app-api.level$' || { echo "car-app-api.level is missing from the APK" >&2; exit 1; }

if [ "$1" = "verify" ]; then
    $BT/apksigner -J-enable-native-access=ALL-UNNAMED verify --print-certs $APK
    $BT/aapt2 dump badging $APK
    cat build/manifest.txt
fi
echo "built $(pwd)/$APK ($(( $(wc -c < $APK) / 1024 )) KB, version $VERSION_NAME ($VERSION_CODE), minSdk $MIN_SDK, targetSdk $TARGET_SDK)"

if [ "$1" = "install" ]; then
    ADB=${ADB:-$(command -v adb || echo $SDK/platform-tools/adb)}
    "$ADB" install -r $APK
    "$ADB" shell am start -n $APP_ID/.MainActivity >/dev/null
    echo "opened AnyAuto on the phone"
fi
