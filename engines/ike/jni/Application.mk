APP_ABI := arm64-v8a x86_64
APP_PLATFORM := android-26
APP_LDFLAGS += -Wl,-z,max-page-size=16384
APP_CFLAGS += -fvisibility=default
