#!/bin/bash -e

. ../../include/path.sh

if [ "$1" == "build" ]; then
	true
elif [ "$1" == "clean" ]; then
	rm -rf _build$ndk_suffix
	exit 0
else
	exit 255
fi

CFLAGS+=" -Os"
export CFLAGS

mkdir -p _build$ndk_suffix
cd _build$ndk_suffix

# Use generic Linux targets with our NDK toolchain env (CC/AR/RANLIB/LDFLAGS)
# to avoid OpenSSL's Android-specific PATH/ANDROID_NDK_ROOT wrapper magic.
case "$ndk_triple" in
	arm*)
	target=linux-armv4
	;;
	aarch64*)
	target=linux-aarch64
	;;
	i686*)
	target=linux-x86-clang
	;;
	x86_64*)
	target=linux-x86_64-clang
	;;
	*)
	exit 1
	;;
esac

args=(
	$target
	shared no-tests no-docs no-apps
	no-legacy no-engine # module stuff
	no-quic # unused, would require extra library (with curl)
	# obscure ciphers not needed for typical TLS/HTTPS usage
	no-{aria,camellia,cast,des,idea,md4,rc2,rc4,rmd160,srp,seed,sm2,sm3,sm4}
	no-autoload-config # there will be no config file
	--libdir=/usr/local/lib # make sure it doesn't pick "lib64"
)

../Configure "${args[@]}"

# Android cannot package versioned .so.<N> sonames, so strip the .<N> suffix.
${SED:-sed} -re 's|(-soname=lib[^ ]+\.so)\.[0-9]+|\1|g' -i Makefile

make -j$cores
make DESTDIR="$prefix_dir" install_sw

# Because /usr/local is a symlink to / inside prefix_dir, paths must not include ..
if pkg-config --libs openssl | grep -qF '../'; then
	echo >&2 "OpenSSL library path is wrong: $(pkg-config --libs openssl)"
	exit 1
fi

rm -f "$prefix_dir/lib/libcrypto.a" "$prefix_dir/lib/libssl.a"
