package com.github.gbandszxc.tvmediaplayer.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.github.gbandszxc.tvmediaplayer.favorites.FavoritesDbHelper
import com.github.gbandszxc.tvmediaplayer.playback.AutoResumeMode
import com.github.gbandszxc.tvmediaplayer.playback.BootCompletedReceiver
import com.github.gbandszxc.tvmediaplayer.ui.UiSettingsStore
import java.io.File
import java.io.InputStream
import java.io.OutputStream

enum class BackupOperationStatus {
    SUCCESS,
    MISSING_SOURCE,
    INVALID_SOURCE,
    FAILED,
}

data class BackupOperationResult(
    val status: BackupOperationStatus,
    val file: File,
    val message: String = "",
)

class SqliteBackupManager(context: Context) {
    private val appContext = context.applicationContext

    fun localBackupFile(): File =
        File(backupDir(), FavoritesDbHelper.DB_NAME)

    fun exportToLocalBackup(): BackupOperationResult =
        exportToFile(localBackupFile())

    fun importFromLocalBackup(): BackupOperationResult =
        importFromFile(localBackupFile())

    fun exportToStream(output: OutputStream): BackupOperationResult {
        val tempFile = File(appContext.cacheDir, FavoritesDbHelper.DB_NAME)
        return runCatching {
            val result = exportToFile(tempFile)
            if (result.status != BackupOperationStatus.SUCCESS) {
                result
            } else {
                tempFile.inputStream().use { input ->
                    output.use { target -> input.copyTo(target) }
                }
                BackupOperationResult(BackupOperationStatus.SUCCESS, tempFile)
            }
        }.getOrElse { ex ->
            BackupOperationResult(BackupOperationStatus.FAILED, tempFile, ex.message.orEmpty())
        }.also {
            tempFile.delete()
        }
    }

    fun importFromStream(input: InputStream): BackupOperationResult {
        val tempFile = File(appContext.cacheDir, "chosen-${FavoritesDbHelper.DB_NAME}")
        return runCatching {
            tempFile.outputStream().use { output ->
                input.use { source -> source.copyTo(output) }
            }
            importFromFile(tempFile)
        }.getOrElse { ex ->
            BackupOperationResult(BackupOperationStatus.FAILED, tempFile, ex.message.orEmpty())
        }.also {
            tempFile.delete()
        }
    }

    fun exportToFile(target: File): BackupOperationResult {
        val source = appContext.getDatabasePath(FavoritesDbHelper.DB_NAME)
        // 导出前关闭共享连接：保证 WAL checkpoint 落盘完整，文件句柄生命周期可控
        FavoritesDbHelper.resetShared(appContext)
        if (!source.exists()) {
            FavoritesDbHelper(appContext).use { it.ensureDefaultPlaylist() }
        }
        return runCatching {
            checkpointDatabase()
            target.parentFile?.mkdirs()
            source.copyTo(target, overwrite = true)
            BackupOperationResult(BackupOperationStatus.SUCCESS, target)
        }.getOrElse { ex ->
            BackupOperationResult(BackupOperationStatus.FAILED, target, ex.message.orEmpty())
        }
    }

    fun importFromFile(source: File): BackupOperationResult {
        if (!source.exists()) {
            return BackupOperationResult(BackupOperationStatus.MISSING_SOURCE, source)
        }
        val verifiedCopy = File(appContext.cacheDir, "favorites-backup-verify.db")
        runCatching {
            source.copyTo(verifiedCopy, overwrite = true)
        }.getOrElse { ex ->
            return BackupOperationResult(BackupOperationStatus.FAILED, source, ex.message.orEmpty())
        }

        if (!isValidFavoritesDatabase(verifiedCopy)) {
            verifiedCopy.delete()
            return BackupOperationResult(BackupOperationStatus.INVALID_SOURCE, source)
        }

        val target = appContext.getDatabasePath(FavoritesDbHelper.DB_NAME)
        return runCatching {
            // 替换主库前关闭共享连接：旧连接持有被覆盖文件的句柄时，后续读写会命中旧页缓存
            FavoritesDbHelper.resetShared(appContext)
            target.parentFile?.mkdirs()
            deleteWalFiles(target)
            verifiedCopy.copyTo(target, overwrite = true)
            FavoritesDbHelper(appContext).use { it.ensureDefaultPlaylist() }
            BootCompletedReceiver.setEnabled(appContext, UiSettingsStore.autoResumeMode(appContext) == AutoResumeMode.BOOT)
            verifiedCopy.delete()
            BackupOperationResult(BackupOperationStatus.SUCCESS, source)
        }.getOrElse { ex ->
            verifiedCopy.delete()
            BackupOperationResult(BackupOperationStatus.FAILED, source, ex.message.orEmpty())
        }
    }

    private fun backupDir(): File =
        File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "backups").apply { mkdirs() }

    private fun checkpointDatabase() {
        // 临时连接执行 checkpoint 后立即关闭，不持有文件句柄
        FavoritesDbHelper(appContext).use { helper ->
            helper.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", emptyArray()).use { cursor ->
                if (cursor.moveToFirst()) {
                    // Force query execution before closing the database.
                }
            }
        }
    }

    private fun isValidFavoritesDatabase(file: File): Boolean {
        return runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                REQUIRED_TABLES.all { table ->
                    db.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name = ?",
                        arrayOf(table)
                    ).use { cursor -> cursor.moveToFirst() }
                }
            }
        }.getOrDefault(false)
    }

    private fun deleteWalFiles(databaseFile: File) {
        File(databaseFile.path + "-wal").delete()
        File(databaseFile.path + "-shm").delete()
    }

    private companion object {
        val REQUIRED_TABLES = listOf(
            "playlists",
            "playlist_tracks",
            "app_settings",
            "smb_connections",
            "browse_anchors"
        )
    }
}
