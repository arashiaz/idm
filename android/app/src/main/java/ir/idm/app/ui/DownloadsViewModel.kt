package ir.idm.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ir.idm.app.IdmApp
import ir.idm.app.R
import ir.idm.app.data.ChunkEntity
import ir.idm.app.data.DebugLog
import ir.idm.app.data.DownloadEntity
import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.SettingsStore
import ir.idm.app.data.UrlExtractor
import ir.idm.app.data.FileNames
import ir.idm.app.data.MimeTypes
import ir.idm.app.service.DownloadService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DownloadsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as IdmApp).repository
    private val settingsStore: SettingsStore = (application as IdmApp).settingsStore

    val downloads: StateFlow<List<DownloadEntity>> = repository.downloads.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    val chunks: StateFlow<Map<Long, List<ChunkEntity>>> = repository.chunks.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyMap(),
    )

    /** In-app diagnostics: the same lines the engine writes, without needing adb. */
    val logLines: StateFlow<List<String>> = DebugLog.lines

    val settings: StateFlow<DownloadSettings> = settingsStore.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DownloadSettings(),
    )

    fun setMaxConnections(value: Int) {
        viewModelScope.launch { settingsStore.setMaxConnections(value) }
    }

    fun setWifiOnly(value: Boolean) {
        viewModelScope.launch { settingsStore.setWifiOnly(value) }
    }

    fun setSpeedLimitKBps(value: Int) {
        viewModelScope.launch { settingsStore.setSpeedLimitKBps(value) }
    }

    fun setNotifyOnFinish(value: Boolean) {
        viewModelScope.launch { settingsStore.setNotifyOnFinish(value) }
    }

    fun setMaxConcurrentDownloads(value: Int) {
        viewModelScope.launch { settingsStore.setMaxConcurrentDownloads(value) }
    }

    fun setSchedule(schedule: ir.idm.app.data.Schedule) {
        viewModelScope.launch { settingsStore.setSchedule(schedule) }
    }

    fun setSortByType(value: Boolean) {
        viewModelScope.launch { settingsStore.setSortByType(value) }
    }

    fun setFolders(video: String, music: String, files: String) {
        viewModelScope.launch { settingsStore.setFolders(video, music, files) }
    }

    /** Hand the finished file to any other app (Telegram, a player, a file manager). */
    fun share(download: DownloadEntity) {
        val uri = download.uri?.let { Uri.parse(it) } ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = download.mimeType ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, null)
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        getApplication<Application>().startActivity(chooser)
    }

    fun pauseAll() {
        DownloadService.pauseAll(getApplication())
    }

    fun resumeAll() {
        DownloadService.resumeAll(getApplication())
    }

    fun enqueue(rawUrl: String) {
        // Several links in the box mean "the same file, more than one host".
        val urls = UrlExtractor.allUrls(rawUrl)
        if (urls.isEmpty()) return
        val url = urls.first()
        val context = getApplication<Application>()
        viewModelScope.launch {
            val name = FileNames.fromUrl(url)
            val id = repository.enqueue(url, name, MimeTypes.forName(name), mirrors = urls.drop(1))
            DownloadService.start(context, id, url)
        }
    }

    /**
     * One tap: open the file, or - for an APK - start the install.
     *
     * Whatever the system answered, the screen says it out loud: silence was the bug the
     * user reported ("باز کردن هیچ کاری نکرد").
     */
    fun open(download: DownloadEntity) {
        val uri = download.uri
        if (uri == null) {
            _messageRes.value = R.string.open_no_file
            return
        }
        val outcome = FileOpener.open(
            context = getApplication(),
            uriString = uri,
            mimeType = download.mimeType,
            fileName = download.fileName,
        )
        _messageRes.value = when (outcome) {
            OpenOutcome.NeedsInstallPermission -> R.string.open_need_install
            OpenOutcome.NoApp -> R.string.open_no_app
            OpenOutcome.Started -> null
        }
    }

    /** A one-shot line for the snackbar; the screen clears it after showing. */
    private val _messageRes = MutableStateFlow<Int?>(null)
    val messageRes: StateFlow<Int?> = _messageRes.asStateFlow()

    fun consumeMessage() {
        _messageRes.value = null
    }

    fun pause(id: Long) {
        DownloadService.pause(getApplication(), id)
    }

    fun resume(download: DownloadEntity) {
        DownloadService.resume(getApplication(), download.id)
    }

    fun cancel(id: Long) {
        DownloadService.cancel(getApplication(), id)
    }

    fun removeFinished() {
        viewModelScope.launch { repository.removeFinished() }
    }

    fun remove(id: Long) {
        viewModelScope.launch { repository.remove(id) }
    }
}
