#!/bin/bash
# 群星音乐·播放器助手（装在 CA1000T 上）构建：javac → dx → aapt → zipalign → apksigner，和 ../android/build.sh 一样的工具
set -e
cd "$(dirname "$0")"
AJ=${AJ:-../android/libs/android-34.jar}
KS=${KS:-../android/release.keystore}
rm -rf build && mkdir -p build/classes build/apk
javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ" -d build/classes $(find src -name '*.java') > build/javac.log 2>&1 || { cat build/javac.log; echo "编译失败"; exit 1; }
(cd build/classes && jar cf ../app.jar com)
dalvik-exchange --dex --min-sdk-version=21 --output=build/apk/classes.dex build/app.jar 2>&1 | grep -v JAVA_TOOL || true
aapt package -f -M AndroidManifest.xml -S res -I "$AJ" -F build/base.apk
(cd build/apk && zip -qr ../base.apk classes.dex)
zipalign -f -p 4 build/base.apk build/aligned.apk
apksigner sign --ks "$KS" --ks-pass pass:"${KSP:-android}" --key-pass pass:"${KSP:-android}" --min-sdk-version 21 --out StarryMusicHelper.apk build/aligned.apk 2>&1 | grep -v JAVA_TOOL || true
rm -f StarryMusicHelper.apk.idsig
ls -la StarryMusicHelper.apk
