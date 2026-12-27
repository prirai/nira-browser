package com.prirai.android.nira.integration

import android.view.View
import android.widget.Toast
import mozilla.components.ui.widgets.SnackbarDelegate

/**
 * Shows context-menu feedback as a native toast. The default delegate draws a snackbar over the
 * address bar, which blocks the toolbar while it is visible.
 */
class ToastSnackbarDelegate : SnackbarDelegate {
    override fun show(
        snackBarParentView: View,
        text: Int,
        subText: String?,
        subTextOverflow: androidx.compose.ui.text.style.TextOverflow?,
        duration: Int,
        isError: Boolean,
        action: Int,
        withDismissAction: Boolean,
        listener: ((v: View) -> Unit)?,
    ) {
        Toast.makeText(snackBarParentView.context, text, Toast.LENGTH_SHORT).show()
    }

    override fun show(
        snackBarParentView: View,
        text: String,
        subText: String?,
        subTextOverflow: androidx.compose.ui.text.style.TextOverflow?,
        duration: Int,
        isError: Boolean,
        action: String?,
        withDismissAction: Boolean,
        listener: ((v: View) -> Unit)?,
    ) {
        Toast.makeText(snackBarParentView.context, text, Toast.LENGTH_SHORT).show()
    }
}
