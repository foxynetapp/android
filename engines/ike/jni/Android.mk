# strongSwan 6.1.0 (../src, from download.strongswan.org, signature checked by build.sh) for Foxy's IKEv2 and
# L2TP/IPsec: libstrongswan, libcharon and libipsec from strongSwan's own makefiles, OpenSSL from this folder's vcpkg
# install (build.sh), and Foxy's glue (foxy/) in place of strongSwan's Android app bridge.
LOCAL_PATH := $(call my-dir)
TOP_DIR := $(LOCAL_PATH)

strongswan_PATH := $(abspath $(TOP_DIR)/../src)
FOXY_TRIPLET := $(if $(filter arm64-v8a,$(TARGET_ARCH_ABI)),arm64-android,x64-android)
FOXY_OPENSSL := $(abspath $(TOP_DIR)/../vcpkg_$(TARGET_ARCH_ABI)/$(FOXY_TRIPLET))
openssl_PATH := $(FOXY_OPENSSL)/include

strongswan_CHARON_PLUGINS := android-log openssl fips-prf random nonce pubkey curve25519 chapoly pkcs1 pkcs8 \
	pem xcbc hmac kdf x509 socket-default eap-identity eap-mschapv2 eap-md5 eap-gtc
strongswan_PLUGINS := $(sort $(strongswan_CHARON_PLUGINS))

include $(strongswan_PATH)/Android.common.mk

strongswan_CFLAGS := \
	-Wno-format -Wno-pointer-sign -Wno-pointer-arith -Wno-sign-compare -Wno-strict-aliasing \
	-Wno-incompatible-function-pointer-types -Wno-int-conversion \
	-DHAVE___BOOL -DHAVE_STDBOOL_H -DHAVE_ALLOCA_H -DHAVE_ALLOCA -DHAVE_CLOCK_GETTIME -DHAVE_DLADDR \
	-DHAVE_PRCTL -DHAVE_SIGWAITINFO -DHAVE_LINUX_UDP_H -DHAVE_IN6ADDR_ANY -DOPENSSL_NO_ENGINE -DCONFIG_H_INCLUDED \
	-DMONOLITHIC -DUSE_IKEV1 -DUSE_IKEV2 -DUSE_BUILTIN_PRINTF -DDEBUG \
	-DROUTING_TABLE=0 -DROUTING_TABLE_PRIO=220 \
	-DVERSION=\"$(strongswan_VERSION)\" -DPLUGINDIR=\"\" -DIPSEC_DIR=\"\" -DIPSEC_PIDDIR=\"\" \
	-DIPSEC_CONFDIR=\"\" -DSTRONGSWAN_CONF=\"\" -DDEV_RANDOM=\"/dev/random\" -DDEV_URANDOM=\"/dev/urandom\"

include $(CLEAR_VARS)
LOCAL_MODULE := libcrypto_static
LOCAL_SRC_FILES := $(FOXY_OPENSSL)/lib/libcrypto.a
LOCAL_EXPORT_C_INCLUDES := $(FOXY_OPENSSL)/include
include $(PREBUILT_STATIC_LIBRARY)

include $(strongswan_PATH)/src/libstrongswan/Android.mk
include $(strongswan_PATH)/src/libipsec/Android.mk
include $(strongswan_PATH)/src/libcharon/Android.mk
include $(TOP_DIR)/foxy/Android.mk
