package com.lahav.placereminders.geo

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

object Locator {
    /** מיקום נוכחי (עד 5 שניות), ואם לא הצליח, המיקום האחרון הידוע. null אם אין הרשאה. */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): Location? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val client = LocationServices.getFusedLocationProviderClient(context)
        val req = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(60_000)
            .setDurationMillis(5_000)
            .build()
        return runCatching { withTimeoutOrNull(6_000) { client.getCurrentLocation(req, null).await() } }.getOrNull()
            ?: runCatching { client.lastLocation.await() }.getOrNull()
    }
}
