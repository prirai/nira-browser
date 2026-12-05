package com.prirai.android.nira.game

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.enableEdgeToEdgeMode
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.theme.NiraTheme
import kotlin.math.abs

/** Native 2048, opened from the browser menu and from the error page's "Play 2048" button. */
class Game2048Activity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgeMode()
        setContent {
            val context = LocalContext.current
            val prefs = UserPreferences(context)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(context),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
                profileTint = false,
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    GameScreen()
                }
            }
        }
    }
}

@Composable
private fun GameScreen() {
    val context = LocalContext.current
    val game = remember { Game2048(context) }
    // Bumped after every state change so the composables below re-read the game.
    var version by remember { mutableIntStateOf(0) }
    val redraw = version

    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Button(onClick = { game.restart(); version++ }) { Text(stringResource(R.string.game_new)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScoreBox(stringResource(R.string.game_score), game.score)
                ScoreBox(stringResource(R.string.game_best), game.best)
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight.takeIf { it.value > 0 } ?: maxWidth)
            Board(game, redraw, onMove = { game.move(it); version++ }, modifier = Modifier.size(side))
            if (game.over || game.showWin) {
                EndOverlay(
                    won = game.showWin,
                    onPrimary = { if (game.showWin) game.keepPlaying() else game.restart(); version++ },
                    onRestart = { game.restart(); version++ },
                )
            }
        }

        Text(
            stringResource(R.string.game_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ScoreBox(label: String, value: Int) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(
            value.toString(),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun Board(game: Game2048, redraw: Int, onMove: (Game2048.Direction) -> Unit, modifier: Modifier) {
    var dx by remember { mutableIntStateOf(0) }
    var dy by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val pad = 8.dp
    val gap = 8.dp
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { dx = 0; dy = 0 },
                    onDragEnd = {
                        val threshold = 40
                        when {
                            abs(dx) < threshold && abs(dy) < threshold -> Unit
                            abs(dx) > abs(dy) -> onMove(if (dx > 0) Game2048.Direction.Right else Game2048.Direction.Left)
                            else -> onMove(if (dy > 0) Game2048.Direction.Down else Game2048.Direction.Up)
                        }
                    },
                ) { _, drag ->
                    dx += drag.x.toInt()
                    dy += drag.y.toInt()
                }
            },
    ) {
        val cell = (maxWidth - pad * 2 - gap * (Game2048.SIZE - 1)) / Game2048.SIZE
        val step = with(density) { (cell + gap).roundToPx() }
        val origin = with(density) { pad.roundToPx() }
        repeat(Game2048.SIZE * Game2048.SIZE) { i ->
            Box(
                Modifier
                    .offset { IntOffset(origin + (i % Game2048.SIZE) * step, origin + (i / Game2048.SIZE) * step) }
                    .size(cell)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        }
        // Merged-away tiles go underneath so the combined tile pops over them.
        val tiles = remember(redraw) { game.tiles.sortedBy { if (it.dying) 0 else 1 } }
        tiles.forEach { tile ->
            key(tile.id) {
                val offset by animateIntOffsetAsState(
                    IntOffset(origin + tile.col * step, origin + tile.row * step),
                    tween(110, easing = FastOutSlowInEasing),
                    label = "tile",
                )
                val scale = remember { Animatable(if (tile.fresh) 0f else 1f) }
                LaunchedEffect(tile.value, tile.fresh, tile.merged) {
                    if (tile.fresh) {
                        scale.snapTo(0f)
                        delay(110)
                        scale.animateTo(1f, tween(160))
                    } else if (tile.merged) {
                        delay(110)
                        scale.animateTo(1.18f, tween(90))
                        scale.animateTo(1f, tween(90))
                    }
                }
                Tile(
                    tile.value,
                    Modifier.offset { offset }.size(cell).graphicsLayer { scaleX = scale.value; scaleY = scale.value },
                )
            }
        }
    }
}

@Composable
private fun Tile(value: Int, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = tileColors(value, scheme)
    Box(
        modifier = modifier.clip(RoundedCornerShape(14.dp)).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            value.toString(),
            color = fg,
            fontWeight = FontWeight.ExtraBold,
            fontSize = when {
                value < 100 -> 32.sp
                value < 1000 -> 26.sp
                value < 10000 -> 20.sp
                else -> 16.sp
            },
        )
    }
}

private fun tileColors(value: Int, scheme: androidx.compose.material3.ColorScheme): Pair<Color, Color> {
    if (value == 0) return scheme.surfaceContainerHighest to scheme.onSurface
    val base = scheme.surfaceContainerHigh
    // 2 = 12% primary, doubling up to 88% at 256, then solid primary.
    val level = Integer.numberOfTrailingZeros(value)
    return when {
        value >= 1024 && value <= 2048 -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        value > 2048 -> scheme.onPrimaryContainer to scheme.primaryContainer
        value >= 512 -> scheme.primary to scheme.onPrimary
        else -> {
            val mix = (0.12f + (level - 1) * 0.11f).coerceAtMost(0.88f)
            lerp(base, scheme.primary, mix) to (if (level >= 5) scheme.onPrimary else scheme.onSurface)
        }
    }
}

@Composable
private fun EndOverlay(won: Boolean, onPrimary: () -> Unit, onRestart: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(if (won) R.string.game_won else R.string.game_over),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Button(onClick = onPrimary) {
                Text(stringResource(if (won) R.string.game_keep_going else R.string.game_try_again))
            }
            if (won) TextButton(onClick = onRestart) { Text(stringResource(R.string.game_new)) }
        }
    }
}
