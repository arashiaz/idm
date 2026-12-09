package ir.idm.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ir.idm.app.IdmApp
import ir.idm.app.data.DownloadEntity
import ir.idm.app.service.DownloadService
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DownloadsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as IdmApp).repository

    val downloads: StateFlow<List<DownloadEntity>> = repository.downloads.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    fun enqueue(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isEmpty()) return
        val context = getApplication<Application>()
        viewModelScope.launch {
            val name = url.substringAfterLast('/').substringBefore('?').ifBlank { "download.bin" }
            val id = repository.enqueue(url, name)
            DownloadService.start(context, id, url)
        }
    }

    fun cancel(id: Long) {
        DownloadService.cancel(getApplication(), id)
    }

    fun remove(id: Long) {
        viewModelScope.launch { repository.remove(id) }
    }
}
