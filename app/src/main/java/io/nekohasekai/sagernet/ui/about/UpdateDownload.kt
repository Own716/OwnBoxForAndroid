// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** One user-requested transfer. No scheduled version checks or automatic installation. */
internal class UpdateDownload(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        fun key(preview: Boolean) = "ownbox-update-${BuildConfig.VERSION_CODE}-$preview"

        fun request(release: UpdateRelease) = OneTimeWorkRequestBuilder<UpdateDownload>()
            .setInputData(release.data())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()

        private fun UpdateRelease.data() = workDataOf(
            "from" to BuildConfig.VERSION_CODE, "tag" to tag, "preview" to preview, "abi" to abi, "size" to size, "digest" to digest,
            "assetId" to assetId, "checksumsId" to checksumsId
        )

        fun release(data: Data) = UpdateRelease(
            data.getString("tag")!!, data.getBoolean("preview", false), data.getString("abi")!!,
            data.getLong("size", 0L), data.getString("digest").orEmpty(),
            assetId = data.getLong("assetId", 0L), checksumsId = data.getLong("checksumsId", 0L)
        )
    }

    // WorkManager uses this notification for expedited workers on Android 11 and earlier.
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channel = "ownbox-app-update"
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(channel,
                applicationContext.getString(R.string.upd_downloading), NotificationManager.IMPORTANCE_LOW))
        }
        return ForegroundInfo(19630, NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(R.drawable.ic_baseline_download_24)
            .setContentTitle(applicationContext.getString(R.string.upd_downloading))
            .setContentText("OwnBox " + release(inputData).version)
            .setOngoing(true).setProgress(0, 0, true).build())
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (inputData.getInt("from", -1) != BuildConfig.VERSION_CODE) return@withContext Result.failure()
        val item = release(inputData)
        if (item.abi != UpdatePackage.installedAbi(applicationContext)) {
            return@withContext Result.failure(workDataOf("integrity" to true))
        }
        val target = UpdatePackage.file(applicationContext, item)
        val temp = File(target.parentFile, "$id.part.apk")
        val http = UpdateHttp()
        try {
            target.parentFile!!.mkdirs()
            setProgress(inputData)
            val expected = try {
                item.checksum(http.text(item.base + "sha256sums.txt", 32 * 1024, item.checksumsId))
            } catch (e: IOException) {
                // GitHub also publishes the SHA-256 for each asset. Never accept conflicting hashes.
                if (e is UpdateIntegrityException || item.digest.isEmpty()) throw e
                ensureActive()
                item.digest.lowercase()
            }
            val checked = item.copy(digest = expected)
            if (UpdatePackage.verified(applicationContext, item, target, expected)) {
                return@withContext Result.success(checked.data())
            }
            target.delete()
            http.get(item.base + item.name, item.assetId) { body ->
                val total = item.size.takeIf { it > 0 } ?: body.contentLength().coerceAtLeast(0)
                if (total > UpdateRelease.MAX_BYTES || total > 0 && body.contentLength() > 0 &&
                    body.contentLength() != total) throw UpdateIntegrityException()
                val start = SystemClock.elapsedRealtime()
                var last = 0L
                var lastBytes = 0L
                var speed = 0L
                var done = 0L
                val input = body.byteStream()
                temp.outputStream().buffered().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n == -1) break
                        done += n
                        if (done > UpdateRelease.MAX_BYTES || total > 0 && done > total) throw UpdateIntegrityException()
                        output.write(buf, 0, n)
                        val elapsed = SystemClock.elapsedRealtime() - start
                        if (elapsed - last >= 300 || done == total) {
                            if (elapsed - last >= 300 || last == 0L) {
                                val rate = (done - lastBytes) * 1000 / (elapsed - last).coerceAtLeast(1)
                                speed = if (last == 0L) rate else (speed * 2 + rate) / 3
                            }
                            lastBytes = done
                            setProgressAsync(Data.Builder().putAll(inputData).putLong("total", total)
                                .putLong("done", done).putLong("speed", speed).build())
                            last = elapsed
                        }
                    }
                }
                if (total > 0 && done != total) throw IOException("Incomplete transfer")
            }
            ensureActive()
            setProgress(Data.Builder().putAll(inputData).putBoolean("verifying", true).build())
            if (!UpdatePackage.verified(applicationContext, item, temp, expected)) throw UpdateIntegrityException()
            ensureActive()
            if (!temp.renameTo(target)) throw IOException("Unable to save package")
            Result.success(checked.data())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Data.Builder().putAll(inputData)
                .putBoolean("integrity", e is UpdateIntegrityException).build())
        } finally {
            temp.delete()
        }
    }
}
