# Include in device makefile to add SillyGirl to system image
# Add to device/<vendor>/<device>/device.mk:
#   $(call inherit-product, path/to/sillygirl/android/product.mk)

LOCAL_PATH := $(call my-dir)

PRODUCT_PACKAGES += SillyGirl

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/privapp-permissions-sillygirl.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/permissions/privapp-permissions-sillygirl.xml
