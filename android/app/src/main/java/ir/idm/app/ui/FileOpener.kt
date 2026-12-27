package ir.idm.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** What actually happened when the user tapped «باز کردن», so the screen can be honest. */
enum class OpenOutcome {
    /** A viewer or the package installer took over. */
    Started,

    /** The APK needs "install unknown apps" for IDM first; the settings screen was opened. */
    NeedsInstallPermission,

    /** Nobody accepted the file; the caller should offer share/copy instead of silence. */
    NoApp,
}

/**
 * Opens a finished download.
 *
 * The plain `ACTION_VIEW` + mime that works for an MP3 does **not** install an APK: on
 * Android 8+ the package installer refuses any request from an app without
 * `REQUEST_INSTALL_PACKAGES`, and the activity closes again instantly, which on the phone
 * looks exactly like "the button did nothing". MIUI adds a second gate (per-app
 * "install unknown apps"), so the flow is:
 *
 *  1. APK without the permission -> send the user straight to IDM's own toggle;
 *  2. `ACTION_VIEW` with the package-archive type and a content-URI grant;
 *  3. the legacy `ACTION_INSTALL_PACKAGE`, which some ROMs still only accept;
 *  4. the share sheet, so the file can go to a file manager or another installer.
 */
object FileOpener {

    const val APK_MIME = "application/vnd.android.package-archive"

    /** `.apk` in the name counts too: some servers hand out `application/octet-stream`. */
    fun isApk(mimeType: String?, fileName: String?): Boolean =
        mimeType == APK_MIME || fileName?.endsWith(".apk", ignoreCase = true) == true

    /** The installer needs this on 8.0+; below that it does not exist, so it is always fine. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    /** IDM's own "install unknown apps" page, not the whole settings app. */
    fun installSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** `ACTION_VIEW` that survives the trip: the type plus an explicit read grant. */
    fun viewIntent(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            // Some receivers only look at ClipData when applying the grant.
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun shareIntent(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    private fun mimeFor(mimeType: String?, fileName: String?): String = when {
        isApk(mimeType, fileName) -> APK_MIME
        mimeType.isNullOrBlank() -> "*/*"
        else -> mimeType
    }

    fun open(context: Context, uriString: String, mimeType: String?, fileName: String?): OpenOutcome {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return OpenOutcome.NoApp
        val mime = mimeFor(mimeType, fileName)
        val apk = mime == APK_MIME

        if (apk && !canInstall(context)) {
            // Nothing else can work before this toggle is on, so do not pretend to try.
            return if (start(context, installSettings(context))) {
                OpenOutcome.NeedsInstallPermission
            } else {
                OpenOutcome.NoApp
            }
        }

        if (start(context, viewIntent(uri, mime))) return OpenOutcome.Started

        if (apk) {
            val legacy = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                setDataAndType(uri, APK_MIME)
                clipData = ClipData.newRawUri("", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (start(context, legacy)) return OpenOutcome.Started
        }

        val chooser = Intent.createChooser(shareIntent(uri, mime), null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (start(context, chooser)) OpenOutcome.Started else OpenOutcome.NoApp
    }

    /**
     * Resolution is deliberately not checked first: on Android 11+ package visibility hides
     * handlers from `resolveActivity`, so asking "is anybody there?" answers "no" for
     * activities that would have accepted the intent. Starting it and catching the
     * exception is the only answer that is always true.
     */
    private fun start(context: Context, intent: Intent): Boolean =
        runCatching { context.startActivity(intent) }.isSuccess
}
