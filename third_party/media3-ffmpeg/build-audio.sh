#!/usr/bin/env bash
# Build the native audio library distributed in the APK. Requires a Linux host and Android NDK r28c.
set -euo pipefail
vendor=$(cd "$(dirname "$0")" && pwd)
destination="$vendor/../../app/src/main/jniLibs"
ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK r28c directory}
export PATH="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
grep -q 'Pkg.Revision = 28.2.13676358' "$ndk/source.properties"
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
cd "$build"
archive=ffmpeg-6.1.7.tar.xz
if [[ -n ${FFMPEG_ARCHIVE:-} ]]; then
    cp "$FFMPEG_ARCHIVE" "$archive"
else
    curl -fLsS --retry 2 "https://ffmpeg.org/releases/$archive" -o "$archive"
fi
echo "bda602e66efa78163a8c6d3280b984f75e680d6fe4d521761fa8d72c816e2e08  $archive" | sha256sum -c -
tar -xf "$archive"
mv ffmpeg-6.1.7 source
cp "$vendor/ffmpeg_jni.cc" .
export LC_ALL=C SOURCE_DATE_EPOCH=0
build_abi() (
    abi=$1 arch=$2 target=$3
    shift 3
    mkdir "$abi"
    cd "$abi"
    ../source/configure --target-os=android --arch="$arch" --enable-cross-compile \
        --cc="$target-clang" --cxx="$target-clang++" --nm=llvm-nm --ar=llvm-ar \
        --ranlib=llvm-ranlib --strip=llvm-strip --enable-pic --disable-autodetect \
        --disable-everything --disable-programs --disable-doc --disable-debug --disable-network \
        --disable-avdevice --disable-avformat --disable-avfilter --disable-swscale --disable-postproc \
        --enable-swresample --disable-gpl --disable-nonfree --enable-small \
        --enable-decoder=ac3,eac3,dca,truehd,mlp,alac,flac,pcm_mulaw,pcm_alaw "$@"
    make -j"${JOBS:-6}" libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a
    "$target-clang++" -shared -static-libstdc++ -O2 -fPIC -I../source -I. \
        -Wl,-z,max-page-size=16384,-soname,libffmpegJNI.so,--exclude-libs,ALL,--gc-sections \
        ../ffmpeg_jni.cc -Wl,--start-group libavcodec/libavcodec.a libswresample/libswresample.a \
        libavutil/libavutil.a -Wl,--end-group -landroid -llog -lm -lz -o libffmpegJNI.so
    llvm-strip --strip-unneeded libffmpegJNI.so
)
build_abi arm64-v8a aarch64 aarch64-linux-android30
build_abi armeabi-v7a arm armv7a-linux-androideabi30 --cpu=armv7-a --disable-neon
build_abi x86_64 x86_64 x86_64-linux-android30 --disable-x86asm
build_abi x86 x86 i686-linux-android30 --disable-x86asm
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    install -Dm644 "$abi/libffmpegJNI.so" "$destination/$abi/libffmpegJNI.so"
done
