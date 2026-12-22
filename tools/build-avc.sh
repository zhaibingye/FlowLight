#!/usr/bin/env bash
# Build the replaceable LGPL AVC decoder. Run from the repo root with a clean, verified source tree.
set -euo pipefail
: "${NDK:=${ANDROID_HOME:?set NDK or ANDROID_HOME}/ndk/30.0.16248370}"
: "${FFSRC:?set FFSRC to unpacked FFmpeg 9.1}"
: "${AVC_BUILD:?set AVC_BUILD to an empty build directory}"
root=$PWD
# FFmpeg assertions include __FILE__. Pass the map to make, outside the embedded configure string.
prefix=$FFSRC
host_opts=()
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  MINGW*|MSYS*)
    host=windows-x86_64
    NDK=$(cygpath -u "$NDK")
    FFSRC=$(cygpath -u "$FFSRC")
    prefix=$(cygpath -m "$FFSRC")
    AVC_BUILD=$(cygpath -u "$AVC_BUILD")
    if [[ -n ${MAKE:-} ]]; then MAKE=$(cygpath -u "$MAKE"); fi
    if [[ -n ${VCToolsInstallDir:-} ]]; then
        # Use the NDK host clang with the MSVC headers and linker for FFmpeg's build tools.
        export PATH="$(cygpath -u "$VCToolsInstallDir")/bin/Hostx64/x64:$PATH"
        host_opts+=("--host-cc=clang --target=x86_64-pc-windows-msvc -fuse-ld=link.exe")
    fi
    ;;
  *) echo "Use Linux or Git Bash on Windows"; exit 1 ;;
esac
tools="$NDK/toolchains/llvm/prebuilt/$host/bin"
[[ -d "$tools" ]] || { echo "Missing Android NDK toolchain: $tools" >&2; exit 1; }
export PATH="$tools:$PATH"
[[ "$(cat "$FFSRC/RELEASE")" = "9.1" ]] || { echo "Expected FFmpeg 9.1" >&2; exit 1; }
command -v "${MAKE:-make}" >/dev/null || { echo "Set MAKE to the GNU Make executable" >&2; exit 1; }
for abi in ${ABIS:-x86_64 x86 armeabi-v7a arm64-v8a}; do
    case "$abi" in
        armeabi-v7a) arch=arm; target=armv7a-linux-androideabi ;;
        arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
        x86) arch=x86; target=i686-linux-android ;;
        x86_64) arch=x86_64; target=x86_64-linux-android ;;
        *) exit 1 ;;
    esac
    echo "Building $abi"
    opts=()
    suffix=""
    if [[ "$abi" = x86 ]]; then
        # i686 swscale inline MMX contains absolute relocations that Android's linker rejects.
        opts+=(--disable-asm)
        suffix="-pic"
    fi
    mkdir -p "$AVC_BUILD/$abi$suffix"
    cd "$AVC_BUILD/$abi$suffix"
    if [[ ! -f ffbuild/config.mak ]]; then
        bash "$FFSRC/configure" "${host_opts[@]}" --enable-cross-compile --target-os=android --arch="$arch" \
          --cc="clang --target=${target}24" --cxx="clang++ --target=${target}24" \
          --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib --strip=llvm-strip \
          --disable-autodetect --disable-programs --disable-doc --disable-debug \
          --disable-network --disable-avdevice --disable-avfilter --disable-swresample \
          --disable-avformat --disable-everything --enable-decoder=h264 --enable-swscale \
          --enable-static --disable-shared --disable-gpl --disable-nonfree --enable-pic \
          --disable-x86asm --disable-runtime-cpudetect --enable-small "${opts[@]}" \
          --extra-cflags="-Os -ffunction-sections -fdata-sections" > configure-summary.txt
    fi
    "${MAKE:-make}" -j"${JOBS:-4}" ECFLAGS="-ffile-prefix-map=$prefix=ffmpeg" libavcodec/libavcodec.a libavutil/libavutil.a libswscale/libswscale.a
    if [[ "${LIBS_ONLY:-0}" = 1 ]]; then continue; fi
    cp "$root/platform/ffmpeg/avc.c" avc.c
    clang --target="${target}24" -shared -Os -fPIC -I"$FFSRC" -I. avc.c \
      -Wl,--gc-sections,--exclude-libs,ALL,-z,max-page-size=16384,-z,defs,-soname,libflowavc.so \
      -Wl,--start-group libavcodec/libavcodec.a libswscale/libswscale.a libavutil/libavutil.a \
      -Wl,--end-group -landroid -lm -lz -latomic -o libflowavc.so
    llvm-strip --strip-unneeded libflowavc.so
    generated="${AVC_OUT:-$root/platform/ffmpeg/generated}"
    out="$generated/jniLibs/$abi"
    mkdir -p "$out"
    cp libflowavc.so "$out/"
    mkdir -p "$generated/assets/licenses"
    cp "$FFSRC/COPYING.LGPLv2.1" "$generated/assets/licenses/FFmpeg-LGPL-2.1.txt"
done
