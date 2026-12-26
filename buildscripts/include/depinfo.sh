#!/bin/bash -e

## Dependency versions
# Make sure to keep v_ndk and v_ndk_n in sync, both are listed on the NDK download page

v_sdk=17093898_latest
v_ndk=r30
v_ndk_n=30.0.16248370
v_sdk_platform=37.2
v_sdk_build_tools=37.0.0

v_luajit=b82d612fe6d4d9901e63cb9fb9d7ddd201b03180
v_unibreak=8.0.1
v_harfbuzz=15.2.0
v_fribidi=1.0.18
v_freetype=2.15.0
v_openssl=3.5.10
v_dav1d=1.6.0
v_libxml2=2.15.4
v_fontconfig=2.18.4
v_libass=9832f26262b36319b971be0cb6c5fff50f619ee9
libass_repository=https://github.com/Laskco/mpvNova-libass.git
v_libplacebo=7.420.0
v_curl=8.24.0
# Pin upstream mpv; download-deps.sh applies the player patches.
v_mpv=b7b815eabe3beb235afb02a209cd080a5053eca3


## Dependency tree

dep_openssl=()
dep_dav1d=()
dep_libxml2=()
dep_ffmpeg=(openssl dav1d libxml2)
dep_freetype2=()
dep_fontconfig=(libxml2 freetype2)
dep_fribidi=()
dep_harfbuzz=()
dep_unibreak=()
dep_libass=(freetype2 fontconfig fribidi harfbuzz unibreak)
dep_luajit=()
dep_libplacebo=()
dep_curl=(openssl)
dep_mpv=(ffmpeg libass luajit libplacebo curl)
dep_mpvnova=(mpv)


## for CI workflow

# pinned ffmpeg revision
v_ci_ffmpeg=n9.1
v_ci_libplacebo=aaafef9d3f42daadb89511a04a83f6355443abae
v_ci_arches=armv7l-arm64-x86-x86_64
v_ci_prefix_mode=full-mpv

# filename used to uniquely identify a build prefix
ci_tarball="prefix-upstream-ndk-${v_ndk}-arches-${v_ci_arches}-mode-${v_ci_prefix_mode}-luajit-${v_luajit:0:8}-unibreak-${v_unibreak}-harfbuzz-${v_harfbuzz}-fribidi-${v_fribidi}-freetype-${v_freetype}-libxml2-${v_libxml2}-fontconfig-${v_fontconfig}-openssl-${v_openssl}-dav1d-${v_dav1d}-libass-fork-${v_libass:0:12}-threads1-asm1-libplacebo-${v_libplacebo}-${v_ci_libplacebo:0:8}-curl-${v_curl}-ffmpeg-${v_ci_ffmpeg}-mpv-${v_mpv:0:8}-feloff2-urlsubs2-fadeatlas2-16krelro1-pcmresume1-mcdrain1-assattr1-spdif1.tgz"
