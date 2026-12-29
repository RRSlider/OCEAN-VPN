#!/usr/bin/env bash
set -eu
B=${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0};J=${ANDROID_JAR:-$ANDROID_HOME/platforms/android-35/android.jar}
mkdir -p out/{classes,dex}
"$B/aapt2" compile --dir res -o out/res.zip
"$B/aapt2" link -I "$J" --manifest AndroidManifest.xml -A assets -o out/test.apk out/res.zip --java out/gen
javac --release 11 -cp "$J" -d out/classes $(find out/gen src -name '*.java')
"$B/d8" --lib "$J" --min-api 30 --output out/dex $(find out/classes -name '*.class')
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('out/test.apk','a',zipfile.ZIP_DEFLATED) as z:
 z.write('out/dex/classes.dex','classes.dex')
 for n in ['libovpnexec.so','libopenvpn.so','liboceanwg.so']:z.write('lib/'+n,'lib/arm64-v8a/'+n)
PY
"$B/zipalign" -f 4 out/test.apk out/aligned.apk
"$B/apksigner" sign --ks "$OCEAN_KEYSTORE" --ks-pass env:OCEAN_KEYSTORE_PASSWORD --out out/OCEAN-VPN.apk out/aligned.apk 2>out/sign.log
