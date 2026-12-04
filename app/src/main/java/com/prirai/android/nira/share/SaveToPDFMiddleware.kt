/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package com.prirai.android.nira.share

import android.content.Context
import android.widget.Toast
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import java.io.File
import java.io.IOException
import kotlinx.coroutines.launch
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.selector.findTab
import mozilla.components.browser.state.state.content.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import mozilla.components.browser.state.action.BrowserAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.Store

/**
 * [BrowserAction] middleware reacting in response to Save to PDF related [Action]s.
 * @property context An Application context.
 */
class SaveToPDFMiddleware(
    private val context: Context,
    private val mainScope: CoroutineScope = CoroutineScope(Dispatchers.Main),
) : Middleware<BrowserState, BrowserAction> {

    override fun invoke(
        store: Store<BrowserState, BrowserAction>,
        next: (BrowserAction) -> Unit,
        action: BrowserAction,
    ) {
        when (action) {
            is EngineAction.SaveToPdfAction -> {
                pendingPreviewTabId = action.tabId
                next(action)
            }

            // The generated PDF reaches the tab as a download; show it instead of saving it.
            is ContentAction.UpdateDownloadAction -> {
                val download = action.download
                if (pendingPreviewTabId == action.sessionId &&
                    download.response != null && download.contentType == "application/pdf"
                ) {
                    pendingPreviewTabId = null
                    preview(store, action.sessionId, download)
                } else {
                    next(action)
                }
            }

            is EngineAction.SaveToPdfCompleteAction -> { }

            is EngineAction.SaveToPdfExceptionAction -> {
                pendingPreviewTabId = null
                Toast.makeText(context, R.string.unable_to_save_to_pdf_error, Toast.LENGTH_SHORT).show()
            }

            is EngineAction.PrintContentAction -> {
                next(action)
            }
            is EngineAction.PrintContentCompletedAction -> { }
            is EngineAction.PrintContentExceptionAction -> {
                Toast.makeText(context, R.string.unable_to_print_page_error, Toast.LENGTH_SHORT).show()
            }
            else -> {
                next(action)
            }
        }
    }

    @Volatile
    private var pendingPreviewTabId: String? = null

    private fun preview(store: Store<BrowserState, BrowserAction>, tabId: String, download: DownloadState) {
        val source = store.state.findTab(tabId)
        ioScope.launch {
            val file = try {
                val dir = File(context.cacheDir, PREVIEW_DIR).apply { mkdirs() }
                dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - DAY_MS }
                    ?.forEach { it.delete() }
                val title = source?.content?.title?.takeIf { it.isNotBlank() } ?: download.fileName?.removeSuffix(".pdf") ?: "page"
                val name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(80) + ".pdf"
                File(dir, "${System.currentTimeMillis()}-$name").also { out ->
                    download.response!!.body.useStream { input -> out.outputStream().use { input.copyTo(it) } }
                }
            } catch (e: IOException) {
                null
            }
            mainScope.launch {
                store.dispatch(ContentAction.CancelDownloadAction(tabId, download.id))
                if (file == null) {
                    Toast.makeText(context, R.string.unable_to_save_to_pdf_error, Toast.LENGTH_SHORT).show()
                } else {
                    context.components.tabsUseCases.addTab(
                        PdfPreviewServer.urlFor(file),
                        selectTab = true,
                        startLoading = true,
                        parentId = tabId,
                        private = source?.content?.private ?: false,
                        contextId = source?.contextId,
                    )
                }
            }
        }
    }

    private companion object {
        const val PREVIEW_DIR = "pdf-preview"
        const val DAY_MS = 24 * 60 * 60 * 1000L
        val ioScope = CoroutineScope(Dispatchers.IO)
    }
}
