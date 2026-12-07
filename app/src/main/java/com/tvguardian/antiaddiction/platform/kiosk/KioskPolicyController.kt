package com.tvguardian.antiaddiction.platform.kiosk

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

class GuardianDeviceAdminReceiver : DeviceAdminReceiver()

sealed interface PolicyResult {
    data object Applied : PolicyResult
    data class Unavailable(val reason: String) : PolicyResult
}

class KioskPolicyController(private val context: Context) {
    private val dpm: DevicePolicyManager? =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    private val adminComponent = ComponentName(context, GuardianDeviceAdminReceiver::class.java)

    fun isDeviceOwner(): Boolean = dpm?.isDeviceOwnerApp(context.packageName) == true

    fun enterWatchAllowlist(allowedPackages: Set<String>): PolicyResult {
        val manager = dpm ?: return PolicyResult.Unavailable("DevicePolicyManager unavailable")
        if (!manager.isDeviceOwnerApp(context.packageName)) {
            return PolicyResult.Unavailable("Not provisioned as Device Owner")
        }
        val list = (allowedPackages + context.packageName).distinct().toTypedArray()
        manager.setLockTaskPackages(adminComponent, list)
        return PolicyResult.Applied
    }

    fun returnToStudyOnly(): PolicyResult {
        val manager = dpm ?: return PolicyResult.Unavailable("DevicePolicyManager unavailable")
        if (!manager.isDeviceOwnerApp(context.packageName)) {
            return PolicyResult.Unavailable("Not provisioned as Device Owner")
        }
        // Shrink Lock Task allowlist to self so disallowed third-party tasks are terminated by DPM.
        manager.setLockTaskPackages(adminComponent, arrayOf(context.packageName))
        return PolicyResult.Applied
    }

    fun releaseLockTaskForParentExit(): PolicyResult {
        val manager = dpm ?: return PolicyResult.Unavailable("DevicePolicyManager unavailable")
        if (!manager.isDeviceOwnerApp(context.packageName)) {
            return PolicyResult.Unavailable("Not provisioned as Device Owner")
        }
        manager.setLockTaskPackages(adminComponent, emptyArray())
        return PolicyResult.Applied
    }
}
