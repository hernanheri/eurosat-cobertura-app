#!/bin/sh
# Compila el APK sin Gradle (aapt2 + javac + d8 + apksigner), igual que TacomaLauncher.
#
#   sh build.sh             -> build/CoberturaIA.apk
#   sh build.sh install     -> además `adb install -r` (teléfono por USB o emulador)
#
# Los modelos se toman de modelos/: config.json, modelo.tflite y modelo_q.tflite
# (los que genera la sección 4 del notebook). El multiespectral NO va al teléfono.
#
# Variables opcionales: ANDROID_HOME, ANDROID_PLATFORM, BUILD_TOOLS, JAVA_HOME,
#                       KEYSTORE, KEYSTORE_PASS, KEY_ALIAS, ABIS
set -e
cd "$(dirname "$0")"

MIN_SDK=24
TARGET_SDK=33
APK=CoberturaIA.apk
ABIS=${ABIS:-"arm64-v8a armeabi-v7a x86_64"}     # teléfonos (arm) y emulador (x86_64)
LITERT=1.4.2

die() { echo "error: $*" >&2; exit 1; }

# ---------- Android SDK ----------
SDK=${ANDROID_HOME:-$ANDROID_SDK_ROOT}
if [ -z "$SDK" ]; then
    for d in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do [ -d "$d" ] && SDK=$d && break; done
fi
[ -n "$SDK" ] && [ -d "$SDK" ] || die "no encuentro el Android SDK; define ANDROID_HOME"
PLATFORM=${ANDROID_PLATFORM:-android-33}
JAR=$SDK/platforms/$PLATFORM/android.jar
[ -f "$JAR" ] || die "falta $PLATFORM: sdkmanager \"platforms;$PLATFORM\""
[ -n "$BUILD_TOOLS" ] || BUILD_TOOLS=$(ls "$SDK/build-tools" | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)
BT=$SDK/build-tools/$BUILD_TOOLS
[ -x "$BT/aapt2" ] || die "faltan build-tools: sdkmanager \"build-tools;34.0.0\""

# ---------- JDK ----------
if [ -n "$JAVA_HOME" ]; then JDK=$JAVA_HOME/bin
elif command -v javac >/dev/null 2>&1; then JDK=$(dirname "$(command -v javac)")
else
    for d in "$HOME"/.jdks/jdk-17* "$HOME"/.jdks/jdk-21* /opt/android-studio/jbr "$HOME/android-studio/jbr"; do
        [ -x "$d/bin/javac" ] && JDK=$d/bin && break
    done
fi
[ -n "$JDK" ] && [ -x "$JDK/javac" ] || die "no encuentro un JDK 17+; define JAVA_HOME"
export JAVA_HOME="${JDK%/bin}"

# ---------- Firma (keystore de debug, se crea si no existe) ----------
KEYSTORE=${KEYSTORE:-$HOME/.android/debug.keystore}
KEYSTORE_PASS=${KEYSTORE_PASS:-android}
KEY_ALIAS=${KEY_ALIAS:-androiddebugkey}
if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$(dirname "$KEYSTORE")"
    "$JDK/keytool" -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" \
        -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi

# ---------- LiteRT (TensorFlow Lite) ----------
MAVEN=https://dl.google.com/android/maven2/com/google/ai/edge/litert
mkdir -p libs
for n in litert litert-api; do
    [ -f "libs/$n-$LITERT.aar" ] || curl -fsSL -o "libs/$n-$LITERT.aar" "$MAVEN/$n/$LITERT/$n-$LITERT.aar" \
        || die "no pude descargar $n-$LITERT.aar"
done

# ---------- Modelos ----------
for f in config.json modelo.tflite; do
    [ -f "modelos/$f" ] || die "falta modelos/$f (cópialo de la carpeta modelos/ que genera el notebook)"
done

echo "SDK $SDK | $PLATFORM | build-tools $BUILD_TOOLS | JDK $JAVA_HOME | LiteRT $LITERT"
rm -rf build && mkdir -p build/gen build/classes build/dex build/assets build/aar build/apk

for n in litert litert-api; do
    mkdir -p "build/aar/$n" && (cd "build/aar/$n" && "$JDK/jar" xf "../../../libs/$n-$LITERT.aar")
done
CP="$JAR:build/aar/litert/classes.jar:build/aar/litert-api/classes.jar"

# assets = ejemplos + modelos RGB (el multiespectral se queda fuera)
cp -r assets/. build/assets/
for f in modelos/config.json modelos/modelo.tflite modelos/modelo_q.tflite; do
    [ -f "$f" ] && cp "$f" build/assets/
done

"$BT/aapt2" compile --dir res -o build/res.zip
# -0 tflite: guardar los modelos sin comprimir dentro del APK
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A build/assets -0 tflite \
    --min-sdk-version $MIN_SDK --target-sdk-version $TARGET_SDK \
    --java build/gen -o build/unsigned.apk build/res.zip

"$JDK/javac" -nowarn -Xlint:-options --release 8 -encoding UTF-8 \
    -classpath "$CP" -d build/classes $(find src build/gen -name '*.java')

"$BT/d8" --min-api $MIN_SDK --lib "$JAR" --output build/dex \
    $(find build/classes -name '*.class') build/aar/litert/classes.jar build/aar/litert-api/classes.jar

# classes.dex y bibliotecas nativas de TFLite (lib/<abi>/libtensorflowlite_jni.so)
cp build/dex/classes*.dex build/apk/
for abi in $ABIS; do
    for n in litert litert-api; do
        if [ -d "build/aar/$n/jni/$abi" ]; then
            mkdir -p "build/apk/lib/$abi" && cp build/aar/$n/jni/$abi/*.so "build/apk/lib/$abi/"
        fi
    done
done
(cd build/apk && "$JDK/jar" uf ../unsigned.apk $(ls))

"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYSTORE_PASS" --ks-key-alias "$KEY_ALIAS" \
    --out "build/$APK" build/aligned.apk

echo "APK: build/$APK ($(du -h "build/$APK" | cut -f1))"

if [ "$1" = install ]; then
    ADB=$SDK/platform-tools/adb
    "$ADB" install -r "build/$APK"
    "$ADB" shell am start -n mx.tecnm.eurosat/.MainActivity >/dev/null
fi
