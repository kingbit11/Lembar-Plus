package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Mengunduh HLS/DASH dan video beraudio terpisah, tetap berjalan walau aplikasi ditinggal. */
class AnimeStreamWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val key = inputData.getString(KEY).orEmpty()

    private suspend fun savedItem() = withContext(Dispatchers.Main) { AnimeDownloads.find(applicationContext, key) }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val title = savedItem()?.title.orEmpty()
        val notification = applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle("Mengunduh anime")
            setContentText(title)
            setSmallIcon(android.R.drawable.stat_sys_download)
            setProgress(0, 0, true)
            setOngoing(true)
        }.build()
        return ForegroundInfo(
            // Tiap unduhan punya notifikasi sendiri, supaya yang selesai tidak menutup yang lain
            id.hashCode(),
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    override suspend fun doWork(): Result {
        val item = savedItem()
        if (item == null || item.done) return Result.success()
        setForegroundSafely()
        return AnimeDownloads.downloadStream(applicationContext, item)
    }

    companion object {
        const val KEY = "key"
    }
}
