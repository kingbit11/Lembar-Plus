package eu.kanade.tachiyomi.animeextension

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import java.util.concurrent.TimeUnit

/** Memeriksa episode baru tiap 6 jam dan memberi notifikasi. */
class AnimeUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val found = AnimeUpdates.checkInBackground(context, AnimeLibrary(context).entries)
        if (found.isNotEmpty()) notify(context, found)
        return Result.success()
    }

    private fun notify(context: Context, titles: List<String>) {
        val manager = NotificationManagerCompat.from(context)
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        if (android.os.Build.VERSION.SDK_INT >= 33 && allowed != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder("anime_updates", NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("Episode baru")
                .build(),
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val notification = NotificationCompat.Builder(context, "anime_updates")
            .setSmallIcon(R.drawable.ic_mihon)
            .setContentTitle("Episode baru: ${titles.size} anime")
            .setContentText(titles.joinToString())
            .setStyle(NotificationCompat.BigTextStyle().bigText(titles.joinToString("\n")))
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        manager.notify(7301, notification)
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AnimeUpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("AnimeUpdate", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
