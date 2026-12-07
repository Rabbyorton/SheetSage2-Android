#!/bin/bash
# Manual APK build (no Gradle): aapt2 + javac + d8 + zipalign + apksigner.
set -e
cd "$(dirname "$0")"
ROOT=~/workspace/sheetsage2-android
SDK=$ROOT/toolchain/sdk
NDK=$SDK/ndk/26.3.11579264
BT=$SDK/build-tools/34.0.0
AJAR=$SDK/platforms/android-34/android.jar
export JAVA_HOME=$ROOT/toolchain/jdk
export PATH=$JAVA_HOME/bin:$PATH
ENGINE=${ENGINE_DIR:-$ROOT/engine/build-16k-fast}

rm -rf build staging
mkdir -p build/classes build/dex staging/lib/arm64-v8a

echo "== staging assets (v1.40: ABCjs notation page) =="
# The ABCjs bundle is the byte-identical vendored copy from Rabby's
# GenerateMIDI app (app/vendor/abcjs/abcjs-basic-min.js, v6.7.3),
# plus the notation.html harness. Loaded by WebViews from
# file:///android_asset/ — fully offline, no network.
mkdir -p staging/assets
cp assets/abcjs-basic-min.js assets/notation.html assets/ABCJS-LICENSE.md staging/assets/
ls -la staging/assets/

echo "== staging native engine (stripped) =="
STRIP=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
$STRIP -o staging/lib/arm64-v8a/libyue_transcribe.so $ENGINE/yue-transcribe
$STRIP -o staging/lib/arm64-v8a/libggml.so $ENGINE/libggml.so
# v1.35: the fast engine is built with GGML_BACKEND_DL +
# GGML_CPU_ALL_VARIANTS — there is no single libggml-cpu.so. The CPU
# backend ships as runtime-dispatched variants; ggml scores them
# against the device's CPU features at load time and picks the best
# (armv8.0_1 baseline runs everywhere; armv8.6_1 brings SDOT+i8mm).
# The armv9.2 SME variants are NOT staged: no phone CPU in scope has
# SME, and such a phone still runs armv9.0_1 — saves ~10 MB.
for v in android_armv8.0_1 android_armv8.2_1 android_armv8.2_2 android_armv8.6_1 android_armv9.0_1; do
  $STRIP -o staging/lib/arm64-v8a/libggml-cpu-$v.so $ENGINE/libggml-cpu-$v.so
done
$STRIP -o staging/lib/arm64-v8a/libggml-base.so $ENGINE/libggml-base.so
# libomp.so: OpenMP runtime needed by libggml-base/libggml-cpu (v1.0
# missed it -> "library libomp.so not found" on device). Ships in NDK.
$STRIP -o staging/lib/arm64-v8a/libomp.so \
  $NDK/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/17/lib/linux/aarch64/libomp.so
# Vulkan backend (Adreno GPU) — built with GGML_VULKAN=ON in build-both.
if [ -f $ENGINE/libggml-vulkan.so ]; then
  $STRIP -o staging/lib/arm64-v8a/libggml-vulkan.so $ENGINE/libggml-vulkan.so
else
  echo "WARNING: libggml-vulkan.so missing — GPU option will fall back to CPU"
fi
# OpenCL backend (Adreno GPU) + the Khronos ICD loader stub it links
# against; on device the loader dispatches to Qualcomm's vendor driver.
if [ -f $ENGINE/libggml-opencl.so ]; then
  $STRIP -o staging/lib/arm64-v8a/libggml-opencl.so $ENGINE/libggml-opencl.so
  $STRIP -o staging/lib/arm64-v8a/libOpenCL.so \
    ${OPENCL_LIB:-$ROOT/engine/opencl-sdk/icd-build-16k/libOpenCL.so}
else
  echo "WARNING: libggml-opencl.so missing — OpenCL GPU option unavailable"
fi
ls -la staging/lib/arm64-v8a/

echo "== resources =="
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJAR --manifest AndroidManifest.xml build/res.zip

echo "== javac =="
find src -name '*.java' > build/sources.txt
javac -source 8 -target 8 -encoding UTF-8 -cp $AJAR -d build/classes @build/sources.txt

echo "== d8 =="
$BT/d8 --min-api 26 --lib $AJAR --output build/dex $(find build/classes -name '*.class')

echo "== package =="
cp build/base.apk build/app-unsigned.apk
(cd build/dex && zip -q ../app-unsigned.apk classes.dex)
(cd staging && zip -q -r ../build/app-unsigned.apk lib assets)
$BT/zipalign -f -p 4 build/app-unsigned.apk build/app-aligned.apk

echo "== sign =="
if [ ! -f sheetsage2.keystore ]; then
  keytool -genkeypair -keystore sheetsage2.keystore -alias sheetsage2 \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass sheetsage2pass -keypass sheetsage2pass \
    -dname "CN=SheetSage2, O=Rabby Bhai, C=BD"
fi
$BT/apksigner sign --ks sheetsage2.keystore --ks-pass pass:sheetsage2pass \
  --key-pass pass:sheetsage2pass --out SheetSage2_v1.40.apk build/app-aligned.apk
$BT/apksigner verify --print-certs SheetSage2_v1.40.apk | head -3
$BT/aapt2 dump badging SheetSage2_v1.40.apk | head -4
ls -la SheetSage2_v1.40.apk
echo "APK_BUILD_DONE"
