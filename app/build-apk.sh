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
ENGINE=$ROOT/engine/build-both

rm -rf build staging
mkdir -p build/classes build/dex staging/lib/arm64-v8a

echo "== staging native engine (stripped) =="
STRIP=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
$STRIP -o staging/lib/arm64-v8a/libyue_transcribe.so $ENGINE/yue-transcribe
$STRIP -o staging/lib/arm64-v8a/libggml.so $ENGINE/libggml.so
$STRIP -o staging/lib/arm64-v8a/libggml-cpu.so $ENGINE/libggml-cpu.so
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
    $ROOT/engine/opencl-sdk/icd-build/libOpenCL.so
else
  echo "WARNING: libggml-opencl.so missing — OpenCL GPU option unavailable"
fi
# MuScriptor engine (SheetStudio v2.0): self-contained C++ binary
# (muscriptor.cpp, MIT) — links only system libc/libm/libdl.
$STRIP -o staging/lib/arm64-v8a/libmuscriptor.so $ROOT/engine/muscriptor/muscriptor_cli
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
(cd staging && zip -q -r ../build/app-unsigned.apk lib)
$BT/zipalign -f -p 4 build/app-unsigned.apk build/app-aligned.apk

echo "== sign =="
if [ ! -f sheetsage2.keystore ]; then
  keytool -genkeypair -keystore sheetsage2.keystore -alias sheetsage2 \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass sheetsage2pass -keypass sheetsage2pass \
    -dname "CN=SheetSage2, O=Rabby Bhai, C=BD"
fi
$BT/apksigner sign --ks sheetsage2.keystore --ks-pass pass:sheetsage2pass \
  --key-pass pass:sheetsage2pass --out SheetSage2.apk build/app-aligned.apk
$BT/apksigner verify --print-certs SheetSage2.apk | head -3
$BT/aapt2 dump badging SheetSage2.apk | head -4
ls -la SheetSage2.apk
echo "APK_BUILD_DONE"
