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
import android.content.ComponentName
import android.text.format.DateFormat
import androidx.activity.result.IntentSenderRequest
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import com.lahav.placereminders.EventLog
import com.lahav.placereminders.Notifier
import com.lahav.placereminders.data.Fire
import com.lahav.placereminders.data.Reminder
import kotlinx.coroutines.tasks.await
import com.lahav.placereminders.R
import com.lahav.placereminders.geo.GeofenceManager

data class HealthState(
    val locationOn: Boolean,
    val fine: Boolean,
    val background: Boolean,
    val notifications: Boolean,
    val batteryExempt: Boolean,
    val geofencesOk: Boolean,
    val isXiaomi: Boolean = false,
    val xiaomiConfirmed: Boolean = true,
) {
    /** מה שחייב כדי שתזכורות יעבדו בכלל. פטור הסוללה מומלץ אבל לא חוסם. */
    val essentialOk get() = locationOn && fine && background && notifications && geofencesOk && (!isXiaomi || xiaomiConfirmed)

    companion object {
        const val KEY_XIAOMI = "xiaomi_ok"

        fun isXiaomi() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

        fun read(context: Context): HealthState {
            fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            return HealthState(
                locationOn = LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)),
                fine = granted(Manifest.permission.ACCESS_FINE_LOCATION),
                background = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                notifications = Notifier.blockedReason(context) == null,
                batteryExempt = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
                geofencesOk = !GeofenceManager.isUnavailable(context),
                isXiaomi = isXiaomi(),
                xiaomiConfirmed = context.getSharedPreferences("ui", 0).getBoolean(KEY_XIAOMI, false),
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
    // "דיוק מיקום של Google": בלעדיו Geofencing לא עובד. Play Services יודע להציג דיאלוג הפעלה.
    var accuracyCheck by remember { mutableIntStateOf(0) }
    var accuracyFix by remember { mutableStateOf<IntentSenderRequest?>(null) }
    val accuracyOk by produceState<Boolean?>(null, accuracyCheck, state) {
        value = runCatching {
            LocationServices.getSettingsClient(context).checkLocationSettings(
                LocationSettingsRequest.Builder()
                    .addLocationRequest(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10_000).build())
                    .build()
            ).await()
            true
        }.getOrElse { e ->
            accuracyFix = (e as? ResolvableApiException)?.let { IntentSenderRequest.Builder(it.resolution).build() }
            false
        }
    }
    val accuracyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        accuracyCheck++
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
        if (accuracyOk == false) {
            HealthRow(R.string.h_accuracy, R.string.h_accuracy_why, false) {
                accuracyFix?.let { accuracyLauncher.launch(it) }
                    ?: context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        } else if (accuracyOk == true) {
            HealthRow(R.string.h_accuracy, null, true) {}
        }
        if (!state.geofencesOk) {
            HealthRow(R.string.h_geofence, R.string.h_geofence_bad, false, fixable = false) {}
        }
        if (state.isXiaomi) XiaomiCard(state.xiaomiConfirmed, appSettings) {
            context.getSharedPreferences("ui", 0).edit { putBoolean(HealthState.KEY_XIAOMI, it) }
            onChanged()
        }

        val (count, at) = GeofenceManager.lastSync(context)
        Text(
            if (at == 0L) stringResource(R.string.sync_never)
            else stringResource(R.string.sync_status, count, DateFormat.format("dd/MM HH:mm", at).toString()),
            style = MaterialTheme.typography.bodySmall,
        )
        if (onDone == null) {
            val title = stringResource(R.string.test_title)
            val place = stringResource(R.string.test_place)
            OutlinedButton(onClick = {
                Notifier.showReminder(context, Reminder(id = "test", title = title, placeName = place, lat = 0.0, lng = 0.0), Fire.ENTER)
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.test_notification)) }
            EventLogCard()
        }
        if (onDone != null) {
            Button(onClick = onDone, enabled = state.fine, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.continue_btn))
            }
        }
    }
}

@Composable
private fun XiaomiCard(confirmed: Boolean, appSettings: () -> Unit, onConfirm: (Boolean) -> Unit) {
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (confirmed) Icons.Filled.CheckCircle else Icons.Filled.Error, null,
                    tint = if (confirmed) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.h_xiaomi), style = MaterialTheme.typography.titleSmall)
            }
            Text(stringResource(R.string.h_xiaomi_why), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    openFirst(
                        context, appSettings,
                        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                    )
                }) { Text(stringResource(R.string.xiaomi_autostart)) }
                OutlinedButton(onClick = {
                    openFirst(
                        context, appSettings,
                        Intent("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY")
                            .putExtra("package_name", context.packageName)
                            .putExtra("package_label", appName),
                    )
                }) { Text(stringResource(R.string.xiaomi_battery)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = confirmed, onCheckedChange = onConfirm)
                Text(stringResource(R.string.xiaomi_done))
            }
        }
    }
}

/** מסכי הגדרות של יצרנים משתנים בין גרסאות; אם המסך הייעודי לא קיים, פותחים את מסך האפליקציה. */
private fun openFirst(context: Context, fallback: () -> Unit, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure { fallback() }
}

@Composable
private fun EventLogCard() {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val lines = remember(version) { EventLog.recent(context) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.log_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.log_hint), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val text = EventLog.recent(context, 400).joinToString("\n")
                    context.startActivity(
                        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
                    )
                }) { Text(stringResource(R.string.share)) }
                OutlinedButton(onClick = { EventLog.clear(context); version++ }) { Text(stringResource(R.string.clear)) }
            }
            if (lines.isEmpty()) Text(stringResource(R.string.log_empty), style = MaterialTheme.typography.bodySmall)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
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
