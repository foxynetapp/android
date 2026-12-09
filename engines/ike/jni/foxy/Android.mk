LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := libfoxyike
LOCAL_SRC_FILES := foxy_ike.c foxy_kernel_ipsec.c foxy_kernel_net.c foxy_esp_packet.c
LOCAL_C_INCLUDES += $(LOCAL_PATH) $(strongswan_PATH)/src/libstrongswan $(strongswan_PATH)/src/libcharon \
	$(strongswan_PATH)/src/libipsec $(strongswan_PATH)/src/libcharon/plugins/kernel_libipsec
LOCAL_CFLAGS := $(strongswan_CFLAGS)
LOCAL_SHARED_LIBRARIES := libstrongswan libcharon libipsec
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
