package com.lahav.placereminders.ui

import android.graphics.Color as AColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.lahav.placereminders.R
import com.lahav.placereminders.data.Place
import com.lahav.placereminders.data.PlaceSearch
import com.lahav.placereminders.data.Reminder
import com.lahav.placereminders.data.Trigger
import com.lahav.placereminders.geo.Locator
import kotlinx.coroutines.launch
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.util.UUID
import kotlin.math.roundToInt

/** תוצאת שמירה, כדי שהמסך יציג שגיאה במקום. */
sealed interface SaveResult {
    data object Ok : SaveResult
    data object TooMany : SaveResult
}

private val TEL_AVIV = GeoPoint(32.0853, 34.7818)

@Composable
fun EditScreen(
    existing: Reminder?,
    padding: PaddingValues,
    onSave: suspend (Reminder) -> SaveResult,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var title by rememberSaveable { mutableStateOf(existing?.title ?: "") }
    var note by rememberSaveable { mutableStateOf(existing?.note ?: "") }
    var placeName by rememberSaveable { mutableStateOf(existing?.placeName ?: "") }
    var hasPoint by rememberSaveable { mutableStateOf(existing != null) }
    var lat by rememberSaveable { mutableDoubleStateOf(existing?.lat ?: TEL_AVIV.latitude) }
    var lng by rememberSaveable { mutableDoubleStateOf(existing?.lng ?: TEL_AVIV.longitude) }
    var radius by rememberSaveable { mutableFloatStateOf((existing?.radiusM ?: Reminder.DEFAULT_RADIUS_M).toFloat()) }
    var trigger by rememberSaveable { mutableStateOf(existing?.trigger ?: Trigger.ENTER) }
    var repeating by rememberSaveable { mutableStateOf(existing?.repeating ?: false) }
    var fast by rememberSaveable { mutableStateOf(existing?.fastMode ?: true) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val map = rememberMap()
    // נקודה שנבחרה מזיזה את המפה רק כשמשנים אותה בכוונה (חיפוש/מיקום), לא בכל ציור
    var recenter by remember { mutableStateOf(existing != null) }

    fun pick(p: GeoPoint, zoom: Double? = null) {
        lat = p.latitude; lng = p.longitude; hasPoint = true
        if (zoom != null) { map.controller.setZoom(zoom); map.controller.animateTo(p) }
    }

    val noResults = stringResource(R.string.search_none)
    val netError = stringResource(R.string.search_error)
    fun runSearch() {
        focus.clearFocus()
        searching = true
        scope.launch {
            when (val r = PlaceSearch.search(query)) {
                is PlaceSearch.Result.Ok -> { results = r.places; message = null }
                PlaceSearch.Result.NoResults -> { results = emptyList(); message = noResults }
                PlaceSearch.Result.NetworkError -> { results = emptyList(); message = netError }
            }
            searching = false
        }
    }

    // מסך חדש: מרכזים על המיקום הנוכחי
    LaunchedEffect(Unit) {
        if (existing == null) {
            Locator.current(context)?.let { map.controller.setZoom(16.0); map.controller.setCenter(GeoPoint(it.latitude, it.longitude)) }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.title_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.note_label)) }, modifier = Modifier.fillMaxWidth())

        OutlinedTextField(
            query, { query = it },
            label = { Text(stringResource(R.string.search_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { runSearch() }),
            trailingIcon = {
                if (searching) CircularProgressIndicator(Modifier.padding(12.dp))
                else IconButton(onClick = { runSearch() }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (results.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
            results.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider()
                Text(
                    p.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable {
                        pick(GeoPoint(p.lat, p.lng), 17.0)
                        if (placeName.isBlank()) placeName = p.name.substringBefore(',').trim()
                        results = emptyList()
                    }.padding(12.dp),
                )
            }
        }

        Text(stringResource(R.string.map_hint), style = MaterialTheme.typography.bodySmall)
        Box(Modifier.fillMaxWidth().height(320.dp)) {
            MapBox(map, hasPoint, lat, lng, radius.roundToInt(), recenter, onRecentered = { recenter = false }) { p -> pick(p) }
            SmallFloatingActionButton(
                onClick = {
                    scope.launch {
                        Locator.current(context)?.let { pick(GeoPoint(it.latitude, it.longitude), 17.0) }
                    }
                },
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            ) { Icon(Icons.Filled.MyLocation, stringResource(R.string.my_location)) }
        }

        OutlinedTextField(placeName, { placeName = it }, label = { Text(stringResource(R.string.place_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

        Text(stringResource(R.string.radius_label, radius.roundToInt()), style = MaterialTheme.typography.titleSmall)
        Slider(
            value = radius, onValueChange = { radius = (it / 50).roundToInt() * 50f },
            valueRange = Reminder.MIN_RADIUS_M.toFloat()..Reminder.MAX_RADIUS_M.toFloat(),
        )
        Text(stringResource(R.string.radius_hint), style = MaterialTheme.typography.bodySmall)

        Text(stringResource(R.string.when_label), style = MaterialTheme.typography.titleSmall)
        val options = listOf(Trigger.ENTER to R.string.trigger_enter, Trigger.EXIT to R.string.trigger_exit, Trigger.BOTH to R.string.trigger_both)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (t, label) ->
                SegmentedButton(
                    selected = trigger == t, onClick = { trigger = t },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(stringResource(label)) }
            }
        }

        SwitchRow(stringResource(R.string.repeating_label), null, repeating) { repeating = it }
        if (trigger.onEnter) SwitchRow(stringResource(R.string.fast_label), stringResource(R.string.fast_hint), fast) { fast = it }

        val needTitle = stringResource(R.string.need_title)
        val needPoint = stringResource(R.string.need_point)
        val tooMany = stringResource(R.string.too_many, Reminder.MAX_ACTIVE)
        Button(
            enabled = !saving,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                when {
                    title.isBlank() -> message = needTitle
                    !hasPoint -> message = needPoint
                    else -> {
                        saving = true
                        scope.launch {
                            val r = (existing ?: Reminder(id = UUID.randomUUID().toString(), title = "", lat = lat, lng = lng)).copy(
                                title = title.trim(), note = note.trim(), placeName = placeName.trim(),
                                lat = lat, lng = lng, radiusM = Reminder.clampRadius(radius.roundToInt()),
                                trigger = trigger, repeating = repeating, fastMode = fast, enabled = true,
                            )
                            when (onSave(r)) {
                                SaveResult.Ok -> onBack()
                                SaveResult.TooMany -> message = tooMany
                            }
                            saving = false
                        }
                    }
                }
            },
        ) { Text(stringResource(R.string.save)) }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun rememberMap(): MapView {
    val context = LocalContext.current
    val map = remember {
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(13.0)
            controller.setCenter(TEL_AVIV)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose {
            lifecycle.removeObserver(obs)
            map.onDetach()
        }
    }
    return map
}

@Composable
private fun MapBox(
    map: MapView,
    hasPoint: Boolean,
    lat: Double,
    lng: Double,
    radiusM: Int,
    recenter: Boolean,
    onRecentered: () -> Unit,
    onLongPress: (GeoPoint) -> Unit,
) {
    val marker = remember { Marker(map).apply { setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); setInfoWindow(null) } }
    val circle = remember {
        Polygon(map).apply {
            fillPaint.color = AColor.argb(50, 30, 107, 82)
            outlinePaint.color = AColor.rgb(30, 107, 82)
            outlinePaint.strokeWidth = 4f
            setInfoWindow(null)
        }
    }
    val events = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?) = false
            override fun longPressHelper(p: GeoPoint?): Boolean { p?.let(onLongPress); return true }
        })
    }
    AndroidView(
        factory = {
            map.overlays.add(0, events)
            map
        },
        modifier = Modifier.fillMaxSize(),
        update = { m ->
            m.overlays.remove(circle); m.overlays.remove(marker)
            if (hasPoint) {
                val p = GeoPoint(lat, lng)
                circle.points = Polygon.pointsAsCircle(p, radiusM.toDouble())
                marker.position = p
                m.overlays.add(circle); m.overlays.add(marker)
                if (recenter) { m.controller.setZoom(16.0); m.controller.setCenter(p); onRecentered() }
            }
            m.invalidate()
        },
    )
}
