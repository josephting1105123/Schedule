package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Marks the widget as live while its session composes, so a refresh leaves it alone, and asks for a
 * catch-up when the session closes without having loaded the latest data.
 */
@Composable
internal fun TrackLiveSession(context: Context, appWidgetId: Int?, loadedGeneration: AtomicInteger) {
    DisposableEffect(appWidgetId) {
        appWidgetId?.let { WidgetDrawn.enterSession(it) }
        onDispose {
            if (appWidgetId != null) {
                WidgetDrawn.leaveSession(appWidgetId)
                if (!WidgetDrawn.isLive(appWidgetId) &&
                    loadedGeneration.get() != MonthWidgetCache.generation.value
                ) {
                    // The refresh skipped this session, and it closed before reloading. The delay
                    // lets it finish closing: an update sent to a closing session is dropped.
                    runCatching {
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            "widget-catch-up-$appWidgetId",
                            ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<WidgetCatchUpWorker>()
                                .setInitialDelay(2, TimeUnit.SECONDS)
                                .setInputData(
                                    workDataOf(WidgetCatchUpWorker.KEY_APP_WIDGET_ID to appWidgetId),
                                )
                                .build(),
                        )
                    }
                }
            }
        }
    }
}
