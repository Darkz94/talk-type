package com.darkz94.talktype

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Android records from the phone's own mic by default, even with Bluetooth earphones connected.
 * This switches the mic to the earphones (Bluetooth headset/BLE audio) while recording.
 * Wired earphones with a mic are used automatically and need nothing here.
 */
class HeadsetMic(context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var active = false

    /** The earphone input device, if one is connected (for AudioRecord.setPreferredDevice). */
    var inputDevice: AudioDeviceInfo? = null
        private set

    /** Turns the earphone mic on. Returns true if earphones are being used. */
    fun enable(): Boolean {
        if (active) return true
        try {
            inputDevice = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { isBluetoothMic(it.type) }
            if (Build.VERSION.SDK_INT >= 31) {
                val dev = audio.availableCommunicationDevices.firstOrNull { isBluetoothMic(it.type) } ?: return false
                active = audio.setCommunicationDevice(dev)
            } else {
                if (inputDevice == null || !audio.isBluetoothScoAvailableOffCall) return false
                @Suppress("DEPRECATION")
                audio.startBluetoothSco()
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = true
                active = true
            }
        } catch (e: Exception) {
            active = false
        }
        return active
    }

    fun disable() {
        if (!active) return
        active = false
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                audio.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audio.stopBluetoothSco()
            }
        } catch (_: Exception) {
        }
        inputDevice = null
    }

    private fun isBluetoothMic(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
}
