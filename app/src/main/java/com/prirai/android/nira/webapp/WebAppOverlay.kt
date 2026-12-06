package com.prirai.android.nira.webapp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import mozilla.components.browser.state.selector.findCustomTab
import mozilla.components.lib.state.ext.observeAsComposableState

/**
 * A small edge handle for web app windows that expands into back, forward, share and
 * extensions, so a web app stays chrome-free until one of them is needed.
 */
@Composable
fun WebAppOverlay(
    tabId: String?,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onShare: (url: String, title: String?) -> Unit,
    onExtensions: () -> Unit,
    onRefresh: () -> Unit,
    onFindInPage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tab by context.components.store.observeAsComposableState { state ->
        tabId?.let { state.findCustomTab(it) }
    }
    var expanded by remember { mutableStateOf(false) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    val canGoBack = tab?.content?.canGoBack == true
    val canGoForward = tab?.content?.canGoForward == true

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .padding(top = 96.dp)
                .offset { IntOffset(0, offsetY.roundToInt()) },
            shape = MaterialTheme.shapes.large.copy(
                topEnd = androidx.compose.foundation.shape.CornerSize(0.dp),
                bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp),
            ),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (expanded) 0.96f else 0.7f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 2.dp,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(width = 28.dp, height = 36.dp)
                        .pointerInput(Unit) { detectTapGestures { expanded = !expanded } }
                        .pointerInput(Unit) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                offsetY = (offsetY + drag.y).coerceAtLeast(-80.dp.toPx())
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        modifier = Modifier.size(20.dp),
                        imageVector = if (expanded) {
                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                        } else {
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft
                        },
                        contentDescription = null,
                    )
                }
                AnimatedVisibility(visible = expanded) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            modifier = Modifier.size(40.dp),
                            onClick = { expanded = false; onBack() },
                            enabled = canGoBack,
                        ) {
                            Icon(modifier = Modifier.size(20.dp), imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                        if (canGoForward) {
                            IconButton(modifier = Modifier.size(40.dp), onClick = { expanded = false; onForward() }) {
                                Icon(
                                    modifier = Modifier.size(20.dp),
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = stringResource(R.string.forward),
                                )
                            }
                        }
                        IconButton(modifier = Modifier.size(40.dp), onClick = {
                            expanded = false
                            tab?.content?.let { onShare(it.url, it.title) }
                        }) {
                            Icon(
                                modifier = Modifier.size(20.dp),
                                painter = painterResource(R.drawable.ios_share_24),
                                contentDescription = stringResource(R.string.share),
                            )
                        }
                        IconButton(modifier = Modifier.size(40.dp), onClick = { expanded = false; onRefresh() }) {
                            Icon(modifier = Modifier.size(20.dp), imageVector = Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                        }
                        IconButton(modifier = Modifier.size(40.dp), onClick = { expanded = false; onFindInPage() }) {
                            Icon(modifier = Modifier.size(20.dp), imageVector = Icons.Default.Search, contentDescription = stringResource(R.string.webapp_find_in_page))
                        }
                        IconButton(modifier = Modifier.size(40.dp), onClick = { expanded = false; onExtensions() }) {
                            Icon(modifier = Modifier.size(20.dp), imageVector = Icons.Default.Extension, contentDescription = stringResource(R.string.extensions))
                        }
                    }
                }
            }
        }
    }
}
