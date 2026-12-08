#!/bin/bash -e

. ../../include/path.sh

if [ "$1" == "build" ]; then
	true
elif [ "$1" == "clean" ]; then
	make clean
	exit 0
else
	exit 255
fi

# LuaJIT only supports in-tree builds and does not keep
# target-specific artifacts apart, so we always do a clean build.
$0 clean

# LuaJIT's host tools must have the same pointer size as the target.
host_cc=gcc
[[ "$ndk_triple" == "arm"* || "$ndk_triple" == "i686"* ]] && host_cc="gcc -m32"

make -j$cores \
	HOST_CC="$host_cc" \
	CROSS="$ndk_triple-" \
	STATIC_CC="$CC -fPIC" DYNAMIC_CC="$CC -fPIC" \
	TARGET_LD="$CC" TARGET_AR="$AR rcus" TARGET_STRIP=llvm-strip \
	TARGET_SYS=Linux BUILDMODE=static \
	PREFIX=/usr/local

make DESTDIR="$prefix_dir" PREFIX=/usr/local install

# Verify pkg-config resolves luajit cleanly inside PKG_CONFIG_SYSROOT_DIR.
if ! pkg-config --exists luajit; then
	echo >&2 "luajit.pc not found by pkg-config"
	exit 1
fi
