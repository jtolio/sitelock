package dev.sitelock

import android.app.admin.DeviceAdminReceiver

/** Required for `dpm set-device-owner dev.sitelock/.AdminReceiver`. */
class AdminReceiver : DeviceAdminReceiver()
