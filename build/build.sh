#!/bin/bash
# usage: build.sh <versionCode> <versionName>
set -e
cd "$(dirname "$0")/.."
TC=/home/claude/tc; AJ=$TC/platforms/android-34/android.jar
VC=$1; VN=$2; PKG=app.ultrazoom.sr
rm -rf out && mkdir -p out/classes out/stage/res
find src -name '*.java' > out/src.txt
javac -source 8 -target 8 -bootclasspath $AJ -cp libs/opencv-4.10.0-java.jar -Xlint:-options -nowarn -encoding UTF-8 -d out/classes @out/src.txt 2>&1 | grep -v "^Picked up" || true
test -n "$(find out/classes -name 'MainActivity.class')"
java -Xmx2g -cp $TC/dx.jar com.android.dx.command.Main --dex --min-sdk-version=26 --output=out/stage/classes.dex out/classes libs/opencv-4.10.0-java.jar 2>&1 | grep -v "^Picked up" || true
test -s out/stage/classes.dex
python3 build/mkres.py out/stage $PKG $VC $VN
cp -r res/* out/stage/res/
mkdir -p out/stage/lib/arm64-v8a && cp libs/arm64-v8a/*.so out/stage/lib/arm64-v8a/   # OpenCV 4.10.0 (3D scan)
mkdir -p dist
python3 build/sign.py out/stage dist/UltraZoomSR-v$VN.apk build/release
