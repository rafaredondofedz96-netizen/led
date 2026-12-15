package com.example.core

/**
 * Pure decision logic determining whether a broadcast / adapter edge represents
 * a genuine car ignition or sleep-resume event (as opposed to spurious mid-drive
 * Android BT STATE_ON chatter or our own BLE controller reconnecting).
 */
internal object CarWakePolicy {

    fun isExplicitCarStartAction(reason: String): Boolean {
        return reason.contains("BOOT", ignoreCase = true) ||
            reason.contains("ACC", ignoreCase = true) ||
            reason.contains("POWER_ON", ignoreCase = true) ||
            reason.contains("POWERON", ignoreCase = true) ||
            reason.contains("WAKEUP", ignoreCase = true) ||
            reason.contains("DREAMING_STOPPED", ignoreCase = true) ||
            reason.contains("MainUI.START", ignoreCase = true) ||
            reason.contains("PACKAGE_REPLACED", ignoreCase = true)
    }

    fun hasGenuineWakeEvidence(
        wasBluetoothOff: Boolean,
        sleptElapsed: Boolean,
        sleptWall: Boolean,
        downtimeWake: Boolean,
        freshBoot: Boolean,
    ): Boolean {
        return wasBluetoothOff || sleptElapsed || sleptWall || downtimeWake || freshBoot
    }

    fun shouldOpenForBluetoothOn(
        wasBluetoothOff: Boolean,
        sleptWall: Boolean,
        downtimeWake: Boolean,
        freshBoot: Boolean,
        isActivityVisible: Boolean,
        autoOpenHandledForCurrentWake: Boolean,
    ): Boolean {
        if (isActivityVisible || autoOpenHandledForCurrentWake) return false
        return hasGenuineWakeEvidence(
            wasBluetoothOff = wasBluetoothOff,
            sleptElapsed = false,
            sleptWall = sleptWall,
            downtimeWake = downtimeWake,
            freshBoot = freshBoot,
        )
    }

    fun shouldOpenForScreenOrDeviceWake(
        wasBluetoothOff: Boolean,
        sleptElapsed: Boolean,
        sleptWall: Boolean,
        downtimeWake: Boolean,
        freshBoot: Boolean,
        isSavedBleDevice: Boolean,
        isActivityVisible: Boolean,
        autoOpenHandledForCurrentWake: Boolean,
    ): Boolean {
        if (isSavedBleDevice || isActivityVisible || autoOpenHandledForCurrentWake) return false
        return hasGenuineWakeEvidence(
            wasBluetoothOff = wasBluetoothOff,
            sleptElapsed = sleptElapsed,
            sleptWall = sleptWall,
            downtimeWake = downtimeWake,
            freshBoot = freshBoot,
        )
    }
}
