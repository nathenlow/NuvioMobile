package com.nuvio.app.features.downloads

import android.app.Service
import java.io.IOException
import java.io.FileNotFoundException
import android.os.SystemClock
import android.os.RemoteException
import android.os.Looper
import android.os.Build
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.Os
import androidx.annotation.RequiresApi

/*
 * Android closes every process that has a file open on a drive when the drive is removed. So the files
 * are opened in a second process (DriveFileService) and the app only gets a stand-in descriptor, whose
 * reads and writes that process carries out. When the drive goes, that process is closed instead of
 * the app, and the app's reads and writes fail with an ordinary error.
 */

private const val OPEN = IBinder.FIRST_CALL_TRANSACTION
private const val SPACE = IBinder.FIRST_CALL_TRANSACTION + 1

/** Runs in its own process, declared with android:process in the manifest. */
@RequiresApi(26)
class DriveFileService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if ((code != OPEN && code != SPACE) || reply == null) return super.onTransact(code, data, reply, flags)
            try {
                if (code == SPACE) {
                    val (free, total) = space(Uri.parse(data.readString()))
                    reply.writeNoException()
                    reply.writeLong(free)
                    reply.writeLong(total)
                    return true
                }
                val descriptor = open(Uri.parse(data.readString()), data.readString()!!)
                reply.writeNoException()
                descriptor.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
            } catch (error: Exception) {
                reply.writeException(IllegalStateException(error.message))
            }
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun space(uri: Uri): Pair<Long, Long> =
        checkNotNull(contentResolver.openFileDescriptor(uri, "r")) { "Cannot open the file" }.use {
            val stats = Os.fstatvfs(it.fileDescriptor)
            stats.f_bavail * stats.f_frsize to stats.f_blocks * stats.f_frsize
        }

    private fun open(uri: Uri, mode: String): ParcelFileDescriptor {
        val real = checkNotNull(contentResolver.openFileDescriptor(uri, mode)) { "Cannot open the file" }
        val thread = HandlerThread("drive-file").apply { start() }
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = Os.fstat(real.fileDescriptor).st_size

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                var total = 0
                while (total < size) {
                    val read = Os.pread(real.fileDescriptor, data, total, size - total, offset + total)
                    if (read <= 0) break
                    total += read
                }
                return total
            }

            override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
                var total = 0
                while (total < size) {
                    total += Os.pwrite(real.fileDescriptor, data, total, size - total, offset + total)
                }
                return total
            }

            override fun onFsync() = Os.fsync(real.fileDescriptor)

            override fun onRelease() {
                runCatching { real.close() }
                thread.quitSafely()
            }
        }
        return getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            if (mode == "r") ParcelFileDescriptor.MODE_READ_ONLY else ParcelFileDescriptor.MODE_READ_WRITE,
            callback,
            Handler(thread.looper),
        )
    }
}

/** The app's side of [DriveFileService]. */
internal object DriveFiles {
    private val lock = Object()
    @Volatile
    private var service: IBinder? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            synchronized(lock) {
                service = binder
                lock.notifyAll()
            }
        }

        // The process was closed; Android starts it again and connects anew.
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    @Synchronized
    fun bind(context: Context) {
        if (bound || Build.VERSION.SDK_INT < 26) return
        bound = context.applicationContext.bindService(
            Intent(context, DriveFileService::class.java),
            connection,
            Context.BIND_AUTO_CREATE,
        )
    }

    /** The helper connects on the main thread, so only other threads can wait for it. */
    private fun await(): IBinder {
        service?.takeIf { it.isBinderAlive }?.let { return it }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            synchronized(lock) {
                val deadline = SystemClock.elapsedRealtime() + 10_000L
                while (service?.isBinderAlive != true) {
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    lock.wait(left.coerceAtMost(200L))
                }
            }
        }
        return service?.takeIf { it.isBinderAlive } ?: throw IOException("The drive helper is not running")
    }

    /** Free and total bytes of the drive holding [uri], or null when it cannot be asked. */
    fun space(uri: Uri): Pair<Long, Long>? = runCatching {
        val remote = await()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeString(uri.toString())
            remote.transact(SPACE, data, reply, 0)
            reply.readException()
            reply.readLong() to reply.readLong()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }.getOrNull()

    fun open(uri: Uri, mode: String): ParcelFileDescriptor {
        val remote = await()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeString(uri.toString())
            data.writeString(mode)
            remote.transact(OPEN, data, reply, 0)
            reply.readException()
            return ParcelFileDescriptor.CREATOR.createFromParcel(reply)
        } catch (error: RemoteException) {
            throw IOException("The drive helper stopped", error)
        } catch (error: IllegalStateException) {
            throw IOException(error.message ?: "Cannot open the file on the drive", error)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/**
 * The address of a drive video, content://<package>.drive/<drive>/<file>, for players, which only
 * take addresses. Reading it goes through the helper.
 */
class DriveFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException()
        DriveFiles.bind(context)
        val document = DownloadsDrive.documentFor(context, uri) ?: throw FileNotFoundException(uri.toString())
        return DriveFiles.open(document, "r")
    }

    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0
}
