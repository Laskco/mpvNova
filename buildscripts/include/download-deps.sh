#!/bin/bash -e

. ./include/depinfo.sh

[ -z "$IN_CI" ] && IN_CI=0
[ -z "$WGET" ] && WGET=wget

mkdir -p deps && cd deps

# openssl
if [ ! -d openssl ]; then
	mkdir openssl
	$WGET https://github.com/openssl/openssl/releases/download/openssl-$v_openssl/openssl-$v_openssl.tar.gz -O - | \
		tar -xz -C openssl --strip-components=1
fi

# dav1d
if [ ! -d dav1d ]; then
	git clone https://github.com/videolan/dav1d
	git -C dav1d checkout "$v_dav1d"
fi

# ffmpeg (always pin to stable release)
if [ ! -d ffmpeg ]; then
	git clone --depth=1 -b "$v_ci_ffmpeg" https://github.com/FFmpeg/FFmpeg ffmpeg
fi

for patch_name in ffmpeg-mediacodec-reconfig-yield; do
	patch="$PWD/../patches/$patch_name.patch"
	if git -C ffmpeg apply --check "$patch" 2>/dev/null; then
		git -C ffmpeg apply "$patch"
	elif ! git -C ffmpeg apply --reverse --check "$patch" 2>/dev/null; then
		echo >&2 "ffmpeg patch $patch_name does not match the dependency checkout."
		exit 1
	fi
done

# freetype2
[ ! -d freetype2 ] && git clone --recurse-submodules https://gitlab.freedesktop.org/freetype/freetype.git freetype2 -b VER-${v_freetype//./-}

# fribidi
if [ ! -d fribidi ]; then
	mkdir fribidi
	$WGET https://github.com/fribidi/fribidi/releases/download/v$v_fribidi/fribidi-$v_fribidi.tar.xz -O - | \
		tar -xJ -C fribidi --strip-components=1
fi

# harfbuzz
if [ ! -d harfbuzz ]; then
	mkdir harfbuzz
	$WGET https://github.com/harfbuzz/harfbuzz/releases/download/$v_harfbuzz/harfbuzz-$v_harfbuzz.tar.xz -O - | \
		tar -xJ -C harfbuzz --strip-components=1
fi

# unibreak
if [ ! -d unibreak ]; then
	mkdir unibreak
	$WGET https://github.com/adah1972/libunibreak/releases/download/libunibreak_${v_unibreak//./_}/libunibreak-${v_unibreak}.tar.gz -O - | \
		tar -xz -C unibreak --strip-components=1
fi

# libxml2
if [ ! -d libxml2 ]; then
	mkdir libxml2
	$WGET https://gitlab.gnome.org/GNOME/libxml2/-/archive/v${v_libxml2}/libxml2-v${v_libxml2}.tar.gz -O - | \
		tar -xz -C libxml2 --strip-components=1
fi

# fontconfig
if [ ! -d fontconfig ]; then
	mkdir fontconfig
	$WGET https://gitlab.freedesktop.org/fontconfig/fontconfig/-/archive/${v_fontconfig}/fontconfig-${v_fontconfig}.tar.gz -O - | \
		tar -xz -C fontconfig --strip-components=1
fi

# libass
if [ ! -d libass ]; then
	git clone "$libass_repository" libass
	git -C libass checkout "$v_libass"
fi
if [ "$(git -C libass rev-parse HEAD)" != "$v_libass" ]; then
	echo >&2 "libass does not match pinned revision $v_libass. Use a clean dependency checkout."
	exit 1
fi

# luajit
if [ ! -d luajit ]; then
	git clone https://github.com/LuaJIT/LuaJIT luajit
	git -C luajit checkout "$v_luajit"
fi
if [ "$(git -C luajit rev-parse HEAD)" != "$v_luajit" ]; then
	echo >&2 "luajit does not match pinned revision $v_luajit. Use a clean dependency checkout."
	exit 1
fi

# libplacebo
if [ ! -d libplacebo ]; then
	git clone https://github.com/haasn/libplacebo
	git -C libplacebo checkout $v_ci_libplacebo
	git -C libplacebo submodule update --init --recursive
fi

# curl
if [ ! -d curl ]; then
	mkdir curl
	$WGET https://curl.se/download/curl-$v_curl.tar.gz -O - | \
		tar -xz -C curl --strip-components=1
fi

# mpv
if [ ! -d mpv ]; then
	git clone https://github.com/mpv-player/mpv
	git -C mpv checkout "$v_mpv"
fi

for patch_name in mpv-dovi-fel-toggle mpv-external-subtitle-url mpv-ass-fade-upload mpv-audiotrack-pcm-resume mpv-audiotrack-iec-hbr mpv-mediacodec-drain-stall mpv-ass-force-attributes; do
	patch="$PWD/../patches/$patch_name.patch"
	if git -C mpv apply --check "$patch" 2>/dev/null; then
		git -C mpv apply "$patch"
	elif ! git -C mpv apply --reverse --check "$patch" 2>/dev/null; then
		echo >&2 "mpv patch $patch_name does not match the dependency checkout."
		exit 1
	fi
done

cd ..
