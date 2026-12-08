package com.lahav.placereminders.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.location.LocationManagerCompat
import com.lahav.placereminders.R
import com.lahav.placereminders.geo.GeofenceManager

data class HealthState(
    val locationOn: Boolean,
    val fine: Boolean,
    val background: Boolean,
    val notifications: Boolean,
    val batteryExempt: Boolean,
    val geofencesOk: Boolean,
) {
    /** מה שחייב כדי שתזכורות יעבדו בכלל. פטור הסוללה מומלץ אבל לא חוסם. */
    val essentialOk get() = locationOn && fine && background && notifications && geofencesOk

    companion object {
        fun read(context: Context): HealthState {
            fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            return HealthState(
                locationOn = LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)),
                fine = granted(Manifest.permission.ACCESS_FINE_LOCATION),
                background = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                notifications = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS),
                batteryExempt = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
                geofencesOk = !GeofenceManager.isUnavailable(context),
            )
        }
    }
}

@SuppressLint("BatteryLife") // שימוש אישי מחוץ ל-Play Store; הפטור קריטי לאמינות
@Composable
fun HealthScreen(state: HealthState, onChanged: () -> Unit, onDone: (() -> Unit)?) {
    val context = LocalContext.current
    val appSettings = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
    val fineLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onChanged() }
    // באנדרואיד 11+ הבקשה מעבירה למסך ההגדרות; אם המשתמש סירב בעבר, פותחים את ההגדרות ישירות
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) appSettings()
        onChanged()
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) appSettings()
        onChanged()
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onDone != null) {
            Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.welcome_text))
        }
        Text(stringResource(R.string.health_intro), style = MaterialTheme.typography.bodyMedium)

        HealthRow(R.string.h_location_on, null, state.locationOn) {
            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
        HealthRow(R.string.h_fine, null, state.fine) {
            fineLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        // הרשאת רקע מבקשים רק אחרי מיקום מדויק (חובה באנדרואיד 11+)
        HealthRow(R.string.h_background, R.string.h_background_why, state.background, enabled = state.fine) {
            if (Build.VERSION.SDK_INT >= 29) bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
        HealthRow(R.string.h_notifications, null, state.notifications) {
            if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        HealthRow(R.string.h_battery, R.string.h_battery_why, state.batteryExempt, warnOnly = true) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, ("package:" + context.packageName).toUri())
                )
            }.onFailure { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        if (!state.geofencesOk) {
            HealthRow(R.string.h_geofence, R.string.h_geofence_bad, false, fixable = false) {}
        }
        if (onDone != null) {
            Button(onClick = onDone, enabled = state.fine, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.continue_btn))
            }
        }
    }
}

@Composable
private fun HealthRow(
    title: Int,
    why: Int?,
    ok: Boolean,
    enabled: Boolean = true,
    warnOnly: Boolean = false,
    fixable: Boolean = true,
    onFix: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
                contentDescription = null,
                tint = when {
                    ok -> Color(0xFF2E7D32)
                    warnOnly -> Color(0xFFEF8F00)
                    else -> MaterialTheme.colorScheme.error
                },
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                if (why != null && !ok) Text(stringResource(why), style = MaterialTheme.typography.bodySmall)
            }
            if (!ok && fixable) {
                Button(onClick = onFix, enabled = enabled) { Text(stringResource(R.string.fix)) }
            }
        }
    }
}
