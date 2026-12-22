package io.github.sirruf.ember.admin

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

/**
 * Device owner of the R1: set once at provisioning, `adb shell dpm set-device-owner io.github.sirruf.ember/.admin.R1AdminReceiver`.
 * Gives the launcher what an ordinary app may not do since Android 10: add and remove Wi-Fi networks,
 * grant its own runtime permissions, turn location on for Wi-Fi scans.
 */
class R1AdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun component(context: Context) = ComponentName(context, R1AdminReceiver::class.java)

        fun isDeviceOwner(context: Context): Boolean =
            context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName)

        /** As device owner grant the launcher its own runtime permissions and turn location on (Wi-Fi scans). */
        fun grantOwnPermissions(context: Context) {
            if (!isDeviceOwner(context)) return
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            val admin = component(context)
            for (p in listOf(
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE,
            )) {
                runCatching { dpm.setPermissionGrantState(admin, context.packageName, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
            }
            runCatching { dpm.setLocationEnabled(admin, true) }
            // Our launcher is HOME for good: after a self-update Android comes back to us, not to another launcher.
            runCatching {
                val home = android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_HOME); addCategory(android.content.Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(admin, home, android.content.ComponentName(context, io.github.sirruf.ember.MainActivity::class.java))
            }
        }
    }
}
