package com.conecode.cloud.features.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

internal class DevicePermissions(
    private val activity: Activity,
    private val prefs: SharedPreferences
) {
    fun isPermissionGranted(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(activity, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun markPermissionAsked(key: String) {
        prefs.edit().putBoolean("perm_asked_$key", true).apply()
    }

    private fun wasPermissionAsked(key: String): Boolean {
        return prefs.getBoolean("perm_asked_$key", false)
    }

    private fun isPermanentlyDenied(key: String, permission: String): Boolean {
        if (isPermissionGranted(permission)) return false
        return wasPermissionAsked(key) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(activity.packageName)
    }

    fun getPermissionState(key: String): String {
        return when (key) {
            "camera" -> when {
                isPermissionGranted(Manifest.permission.CAMERA) -> "granted"
                isPermanentlyDenied("camera", Manifest.permission.CAMERA) -> "permanently_denied"
                else -> "denied"
            }
            "photos" -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> when {
                    isPermissionGranted(Manifest.permission.READ_MEDIA_IMAGES) -> "granted"
                    isPermissionGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> "limited"
                    isPermanentlyDenied("photos", Manifest.permission.READ_MEDIA_IMAGES) -> "permanently_denied"
                    else -> "denied"
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> when {
                    isPermissionGranted(Manifest.permission.READ_MEDIA_IMAGES) -> "granted"
                    isPermanentlyDenied("photos", Manifest.permission.READ_MEDIA_IMAGES) -> "permanently_denied"
                    else -> "denied"
                }
                else -> when {
                    isPermissionGranted(Manifest.permission.READ_EXTERNAL_STORAGE) -> "granted"
                    isPermanentlyDenied("photos", Manifest.permission.READ_EXTERNAL_STORAGE) -> "permanently_denied"
                    else -> "denied"
                }
            }
            "microphone" -> when {
                isPermissionGranted(Manifest.permission.RECORD_AUDIO) -> "granted"
                isPermanentlyDenied("microphone", Manifest.permission.RECORD_AUDIO) -> "permanently_denied"
                else -> "denied"
            }
            "notifications" -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> when {
                    isPermissionGranted(Manifest.permission.POST_NOTIFICATIONS) -> "granted"
                    isPermanentlyDenied("notifications", Manifest.permission.POST_NOTIFICATIONS) -> "permanently_denied"
                    else -> "denied"
                }
                else -> if (NotificationManagerCompat.from(activity).areNotificationsEnabled()) "granted" else "permanently_denied"
            }
            "storage" -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> "auto"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> when {
                    isPermissionGranted(Manifest.permission.READ_EXTERNAL_STORAGE) -> "granted"
                    isPermanentlyDenied("storage", Manifest.permission.READ_EXTERNAL_STORAGE) -> "permanently_denied"
                    else -> "denied"
                }
                else -> when {
                    isPermissionGranted(Manifest.permission.WRITE_EXTERNAL_STORAGE) &&
                        isPermissionGranted(Manifest.permission.READ_EXTERNAL_STORAGE) -> "granted"
                    isPermanentlyDenied("storage", Manifest.permission.WRITE_EXTERNAL_STORAGE) -> "permanently_denied"
                    else -> "denied"
                }
            }
            "battery_optimization" -> if (isIgnoringBatteryOptimizations()) "granted" else "denied"
            "network", "vibrate", "audio_settings" -> "auto"
            else -> "denied"
        }
    }

    fun buildPermissionsSnapshotJson(): String {
        val keys = listOf(
            "camera",
            "photos",
            "microphone",
            "notifications",
            "storage",
            "battery_optimization",
            "network",
            "vibrate",
            "audio_settings"
        )
        val states = JSONObject()
        for (k in keys) {
            states.put(k, getPermissionState(k))
        }
        return JSONObject().apply {
            put("platform", "android")
            put("sdkInt", Build.VERSION.SDK_INT)
            put("permissions", states)
        }.toString()
    }

    fun runtimePermissionsForKey(key: String): Array<String> {
        return when (key) {
            "camera" -> arrayOf(Manifest.permission.CAMERA)
            "photos" -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                    arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
                else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            "microphone" -> arrayOf(Manifest.permission.RECORD_AUDIO)
            "notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                emptyArray()
            }
            "storage" -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> emptyArray()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                else -> arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            else -> emptyArray()
        }
    }
}
