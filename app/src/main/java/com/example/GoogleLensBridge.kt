package com.example

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Lossless full-resolution official Google Lens bridge using a single overwritten PNG cache file
 * served via FileProvider (keeps Gallery clean and preserves faint/blurry pixel details).
 */
object GoogleLensBridge {
    private const val FILE_PROVIDER_AUTHORITY = "com.iqoo.quickassist.fileprovider"
    private const val CACHE_DIR_NAME = "lens_cache"
    private const val CACHE_FILE_NAME = "lens_screen.png"
    private const val PKG_GOOGLE_LENS = "com.google.ar.lens"
    private const val PKG_GOOGLE_APP = "com.google.android.googlequicksearchbox"
    private const val PKG_GOOGLE_TRANSLATE = "com.google.android.apps.translate"

    private val mainHandler = Handler(Looper.getMainLooper())

    fun openInGoogleLens(context: Context, bitmap: Bitmap) {
        val appContext = context.applicationContext
        if (bitmap.isRecycled) {
            showToast(appContext, "ছবি পাওয়া যায়নি, আবার চেষ্টা করুন")
            return
        }
        val uri = try {
            writeLosslessPng(appContext, bitmap)
        } catch (_: Exception) {
            showToast(appContext, "ছবি সংরক্ষণ করা যায়নি")
            return
        }
        launchLensIntent(appContext, uri)
    }

    suspend fun openInGoogleLensAsync(context: Context, bitmap: Bitmap): Boolean {
        val appContext = context.applicationContext
        if (bitmap.isRecycled) {
            showToast(appContext, "ছবি পাওয়া যায়নি, আবার চেষ্টা করুন")
            return false
        }
        val uri = withContext(Dispatchers.IO) {
            try {
                writeLosslessPng(appContext, bitmap)
            } catch (_: Exception) {
                null
            }
        }
        if (uri == null) {
            showToast(appContext, "ছবি সংরক্ষণ করা যায়নি")
            return false
        }
        return withContext(Dispatchers.Main.immediate) {
            launchLensIntent(appContext, uri)
        }
    }

    private fun writeLosslessPng(context: Context, bitmap: Bitmap): android.net.Uri {
        val cacheFolder = File(context.cacheDir, CACHE_DIR_NAME)
        if (!cacheFolder.exists()) {
            cacheFolder.mkdirs()
        }
        val outFile = File(cacheFolder, CACHE_FILE_NAME)
        FileOutputStream(outFile, false).use { out ->
            val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.flush()
            if (!ok) throw IllegalStateException("PNG compression failed")
        }
        return FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, outFile)
    }

    private fun launchLensIntent(context: Context, uri: android.net.Uri): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("screen", uri)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        val pm = context.packageManager
        val resolved = try {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(sendIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        val lensPriority = resolved.firstOrNull { ri ->
            ri.activityInfo?.packageName == PKG_GOOGLE_LENS
        } ?: resolved.firstOrNull { ri ->
            val info = ri.activityInfo ?: return@firstOrNull false
            if (info.packageName != PKG_GOOGLE_APP) return@firstOrNull false
            val className = info.name.orEmpty()
            val label = try {
                ri.loadLabel(pm).toString()
            } catch (_: Exception) {
                ""
            }
            className.contains("lens", ignoreCase = true) ||
                label.contains("lens", ignoreCase = true)
        } ?: resolved.firstOrNull { ri ->
            ri.activityInfo?.packageName == PKG_GOOGLE_TRANSLATE
        }

        if (lensPriority?.activityInfo == null) {
            showToast(context, "Play Store থেকে Google Lens অ্যাপটি ইনস্টল করে নিন")
            return false
        }

        val targetPkg = lensPriority.activityInfo.packageName
        val targetCls = lensPriority.activityInfo.name

        return try {
            context.grantUriPermission(
                targetPkg,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            sendIntent.component = ComponentName(targetPkg, targetCls)
            context.startActivity(sendIntent)
            true
        } catch (_: Exception) {
            showToast(context, "Play Store থেকে Google Lens অ্যাপটি ইনস্টল করে নিন")
            false
        }
    }

    private fun showToast(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
}
