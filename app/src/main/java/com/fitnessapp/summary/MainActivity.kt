package com.fitnessapp.summary

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import com.fitnessapp.summary.ui.navigation.AppNavigation
import com.fitnessapp.summary.ui.theme.FitnessSummaryTheme

class MainActivity : ComponentActivity() {
    private var nutritionOpenRequest by mutableLongStateOf(0L)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("openNutrition", false)) nutritionOpenRequest = System.nanoTime()
    }

    override fun onStart() {
        super.onStart()
        val app = application as FitnessSummaryApp
        app.snapshotSync.ensurePeriodic()
        app.snapshotSync.enqueueNow()
        app.nutritionSync.enqueueNow()
        app.launchPersistent { app.scaleSync.refreshForeground() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra("openNutrition", false) == true) nutritionOpenRequest = System.nanoTime()

        val app = application as FitnessSummaryApp

        // Refresh on every launch. Health Connect offers no change notifications, so
        // opening the app is the trigger - and the window is wide enough to pick up
        // days the watch backfilled since last time (see HealthSyncManager).
        app.launchPersistent {
            if (app.healthConnect.isAvailable && app.healthConnect.grantedPermissions().isNotEmpty()) {
                app.healthSync.syncRecent()
            }
        }

        // Same trigger, same window, for the unofficial Garmin source - only if the
        // user has actually logged in (most installs never will, and that's fine).
        app.launchPersistent {
            if (app.garminAuth.isLoggedIn) {
                app.garminSync.syncRecent()
            }
            // The foreground weight read is independent of Garmin.
            // Keep the existing opt-in upload on a cold start.
            if (app.garminAuth.isLoggedIn && app.scaleSync.uploadToGarmin && app.scaleSync.hasAnySource()) {
                app.scaleSync.sync()
            }
        }

        setContent {
            FitnessSummaryTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppNavigation(app = app, openNutritionRequest = nutritionOpenRequest)
                }
            }
        }
    }
}
