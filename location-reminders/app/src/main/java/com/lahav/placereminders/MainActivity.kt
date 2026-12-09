package com.lahav.placereminders

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lahav.placereminders.data.Reminder
import com.lahav.placereminders.geo.GeoMath
import com.lahav.placereminders.geo.GeofenceManager
import com.lahav.placereminders.geo.Locator
import com.lahav.placereminders.ui.EditScreen
import com.lahav.placereminders.ui.HealthScreen
import com.lahav.placereminders.ui.HealthState
import com.lahav.placereminders.ui.ListScreen
import com.lahav.placereminders.ui.SaveResult
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // הממשק בעברית בלבד, אז RTL תמיד, גם אם שפת הטלפון אנגלית
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AppTheme { Root() }
            }
        }
    }
}

private sealed interface Screen {
    data object List : Screen
    data class Edit(val id: String?) : Screen
    data object Health : Screen
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root() {
    val context = LocalContext.current
    val store = remember { Engine.store(context) }
    val items by store.items.collectAsStateWithLifecycle()
    val uiScope = rememberCoroutineScope()
    val tooManyText = stringResource(R.string.too_many, Reminder.MAX_ACTIVE)
    var health by remember { mutableStateOf(HealthState.read(context)) }
    val onboarded = remember { context.getSharedPreferences("ui", 0) }
    var screen by rememberSaveable(stateSaver = screenSaver) {
        mutableStateOf(if (onboarded.getBoolean("onboarded", false)) Screen.List else Screen.Health)
    }

    // בכל חזרה לאפליקציה: בודקים הרשאות ורושמים geofences מחדש (רשת ביטחון זולה)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        health = HealthState.read(context)
        uiScope.launch {
            GeofenceManager.sync(context)
            health = HealthState.read(context)
        }
    }

    BackHandler(enabled = screen != Screen.List && onboarded.getBoolean("onboarded", false)) { screen = Screen.List }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (val s = screen) {
                            Screen.List -> stringResource(R.string.app_name)
                            Screen.Health -> stringResource(R.string.health_title)
                            is Screen.Edit -> stringResource(if (s.id == null) R.string.new_reminder else R.string.edit_reminder)
                        }
                    )
                },
                navigationIcon = {
                    if (screen != Screen.List && onboarded.getBoolean("onboarded", false)) {
                        IconButton(onClick = { screen = Screen.List }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    if (screen == Screen.List) IconButton(onClick = { screen = Screen.Health }) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.settings))
                    }
                },
            )
        },
        floatingActionButton = {
            if (screen == Screen.List) FloatingActionButton(onClick = { screen = Screen.Edit(null) }) {
                Icon(Icons.Filled.Add, stringResource(R.string.add))
            }
        },
    ) { padding ->
        when (val s = screen) {
            Screen.List -> ListScreen(
                items = items,
                healthOk = health.essentialOk,
                padding = padding,
                onOpen = { screen = Screen.Edit(it.id) },
                onToggle = { r, on ->
                    uiScope.launch {
                        if (save(context, r.copy(enabled = on)) == SaveResult.TooMany) {
                            Toast.makeText(context, tooManyText, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onDelete = { r ->
                    uiScope.launch {
                        store.delete(r.id)
                        GeofenceManager.sync(context)
                    }
                },
                onHealth = { screen = Screen.Health },
            )
            is Screen.Edit -> EditScreen(
                existing = s.id?.let { store.get(it) },
                padding = padding,
                onSave = { save(context, it) },
                onBack = { screen = Screen.List },
            )
            Screen.Health -> androidx.compose.foundation.layout.Box(Modifier.padding(padding)) {
                HealthScreen(
                    state = health,
                    onChanged = { health = HealthState.read(context) },
                    onDone = if (onboarded.getBoolean("onboarded", false)) null else ({
                        onboarded.edit().putBoolean("onboarded", true).apply()
                        screen = Screen.List
                    }),
                )
            }
        }
    }
}

/**
 * שמירה: אכיפת מגבלת geofences, וחישוב "האם אני כבר שם" כדי שתזכורת שנוצרת
 * במקום עצמו לא תקפוץ מיד.
 */
private suspend fun save(context: android.content.Context, r: Reminder): SaveResult {
    val store = Engine.store(context)
    if (r.enabled) {
        val activeOthers = store.items.value.count { it.enabled && it.id != r.id }
        if (activeOthers >= Reminder.MAX_ACTIVE) return SaveResult.TooMany
    }
    val prev = store.get(r.id)
    val placeChanged = prev == null || prev.lat != r.lat || prev.lng != r.lng || prev.radiusM != r.radiusM || !prev.enabled
    val inside = if (r.enabled && placeChanged) {
        Locator.current(context)?.let { GeoMath.distanceM(it.latitude, it.longitude, r.lat, r.lng) <= r.radiusM } ?: false
    } else r.inside
    store.upsert(r.copy(inside = inside))
    if (r.enabled) EventLog.log(
        context,
        context.getString(R.string.saved_log, r.title, context.getString(if (inside) R.string.inside_word else R.string.outside_word)),
    )
    GeofenceManager.sync(context)
    return SaveResult.Ok
}

private val screenSaver = androidx.compose.runtime.saveable.Saver<Screen, String>(
    save = {
        when (it) {
            Screen.List -> "list"
            Screen.Health -> "health"
            is Screen.Edit -> "edit:" + (it.id ?: "")
        }
    },
    restore = {
        when {
            it == "health" -> Screen.Health
            it.startsWith("edit:") -> Screen.Edit(it.removePrefix("edit:").ifEmpty { null })
            else -> Screen.List
        }
    },
)

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val green = Color(0xFF1E6B52)
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFF7FD3B3))
        else lightColorScheme(primary = green, secondary = green),
        content = content,
    )
}
