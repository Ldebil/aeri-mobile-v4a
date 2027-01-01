package io.github.grapedjuice.ytmrs.ui.home

import androidx.compose.foundation.shape.CircleShape
import io.github.grapedjuice.ytmrs.player.PlaySource
import io.github.grapedjuice.ytmrs.player.SourceKind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.innertube.Card
import io.github.grapedjuice.ytmrs.innertube.Target
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.unit.em
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.grapedjuice.ytmrs.ui.Bone
import io.github.grapedjuice.ytmrs.ui.Cover
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.LocalListedId
import io.github.grapedjuice.ytmrs.ui.LocalSpec
import io.github.grapedjuice.ytmrs.ui.LookStyle
import io.github.grapedjuice.ytmrs.ui.Route
import io.github.grapedjuice.ytmrs.ui.Ytm
import io.github.grapedjuice.ytmrs.ui.listKey
import io.github.grapedjuice.ytmrs.ui.openCard
import io.github.grapedjuice.ytmrs.ui.steps.Spot
import io.github.grapedjuice.ytmrs.ui.steps.stepSpot
import io.github.grapedjuice.ytmrs.ui.windowWidth

/** What is pinned and the feed's first songs, as the speed dial. Its heading opens the rest of them. */
internal val speedDialSection = HomeSection { feed ->
    val ui = feed.ui
    val pins = feed.setup.pins
    val tiles = DialPins.tiles(pins, feed.layout?.dial.orEmpty())
    if (tiles.isNotEmpty()) {
        val m = feed.next()
        val head = feed.heading(m)
        item(key = "title/dial", contentType = "title") {
            val title = stringResource(R.string.speed_dial)
            HomeHeading(title, head, feed.arrange, size = 22.sp) {
                val shelf = feed.layout?.dialShelf
                val page = shelf?.takeIf { pins.isEmpty() && it.more != null }?.let(::routeForAll)
                ui.go(page ?: Route.Cards(title, (pins + shelf?.cards().orEmpty()).distinctBy { it.target.listKey }))
            }
        }
        item(key = "dial") {
            val source = PlaySource(SourceKind.Songs, stringResource(R.string.speed_dial))
            val songs = tiles.mapNotNull { (it.target as? Target.Song)?.track }
            Box(m) {
                SpeedDial(
                    tiles, pins.size, feed.state.mediaId, onOpen = { openCard(it, ui, null) }, onLongPress = feed.cardMenu,
                    onShuffle = if (songs.size > 1) ({ feed.player.playAll(songs.shuffled(), source) }) else null,
                )
            }
        }
    }
}

/** The liked songs under the speed dial, in the same pages. Its heading opens all of them. */
internal val likedSection = HomeSection { feed ->
    val ui = feed.ui
    val songs = feed.liked.take(DialPins.MAX)
    if (songs.isNotEmpty()) {
        val m = feed.next()
        val head = feed.heading(m)
        item(key = "title/liked", contentType = "title") {
            HomeHeading(stringResource(R.string.liked_songs), head, feed.arrange, size = 22.sp) { ui.go(Route.Liked) }
        }
        item(key = "liked") {
            Box(m) {
                SpeedDial(
                    songs.map { it.asCard() }, 0, feed.state.mediaId, onOpen = { openCard(it, ui, null) }, onLongPress = feed.cardMenu,
                    onShuffle = null,
                    onAll = { ui.go(Route.Liked) },
                )
            }
        }
    }
}

private const val PAGE = 9

/**
 * Pages of a 3 by 3 grid, swiped sideways: the first [pinned] of [tiles] are the listener's own.
 * The action tile is All for liked songs, or Shuffle all for the speed dial.
 */
@Composable
internal fun SpeedDial(tiles: List<Card>, pinned: Int, playing: String?, onOpen: (Card) -> Unit, onLongPress: (Card) -> Unit, onShuffle: (() -> Unit)?, onAll: (() -> Unit)? = null) {
    val listed = LocalListedId.current
    // null stands for the action tile. All and Shuffle are appended after the song tiles.
    val cells: List<Card?> = when {
        onAll != null -> tiles.toMutableList<Card?>().apply { add(null) }
        onShuffle != null -> tiles.toMutableList<Card?>().apply { add(null) }
        else -> tiles
    }
    val pages = (cells.size + PAGE - 1) / PAGE
    val pager = rememberPagerState { pages }
    // With one page the grid is as tall as it needs; with more, every page has three rows.
    val rows = if (pages > 1) 3 else (cells.size + 2) / 3
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 16.dp), pageSpacing = 8.dp, verticalAlignment = Alignment.Top) { page ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in 0 until rows) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (col in 0 until 3) {
                            val i = page * PAGE + row * 3 + col
                            val tile = Modifier.weight(1f).aspectRatio(1f)
                            val c = cells.getOrNull(i)
                            when {
                                c != null -> {
                                    val id = (c.target as? Target.Song)?.track?.id
                                    // Pins come first, so a pin's place among the tiles is its place among the cells, but for Shuffle.
                                    val own = tiles.indexOf(c) < pinned
                                    DialTile(c, own, id != null && (id == playing || id == listed), tile, { onLongPress(c) }) { onOpen(c) }
                                }
                                i < cells.size && onAll != null -> AllTile(tile, onAll)
                                i < cells.size && onShuffle != null -> ShuffleTile(tile, onShuffle)
                                else -> Spacer(tile)
                            }
                        }
                    }
                }
            }
        }
        if (pages > 1) {
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(pages) { p ->
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Ytm.text.copy(alpha = if (p == pager.currentPage) 0.9f else 0.3f)))
                }
            }
        }
    }
}

/** The grid while Home loads. */
@Composable
internal fun DialBones() {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { Bone(Modifier.weight(1f).aspectRatio(1f), Ytm.corners.card(20)) }
            }
        }
    }
}

/**
 * The shade under a speed dial title: clear down to 45% of the tile, then easing in to 75%
 * black at the bottom. The ease (smoothstep, in 12 steps) starts flat, so no edge shows where
 * the shade begins, even on a white cover.
 */
private val DialScrim: Brush = run {
    val start = 0.45f
    val steps = 12
    val stops = Array(steps + 1) { i ->
        val t = i / steps.toFloat()
        val eased = t * t * (3f - 2f * t)
        (start + (1f - start) * t) to Color.Black.copy(alpha = 0.75f * eased)
    }
    Brush.verticalGradient(0f to Color.Transparent, *stops)
}

@Composable
private fun DialTile(c: Card, pinned: Boolean, playing: Boolean, modifier: Modifier, onLongPress: () -> Unit, onClick: () -> Unit) {
    val shape = Ytm.corners.card(20)
    Box(modifier.stepSpot(Spot.Song, here = c.target is Target.Song).clip(shape).combinedClickable(onLongClick = onLongPress, onClick = onClick)) {
        Cover(c.thumbs, (windowWidth() - 48.dp) / 3, Modifier.fillMaxSize(), shape)
        Box(Modifier.fillMaxSize().background(DialScrim))
        if (pinned) {
            Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(22.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Pin, contentDescription = stringResource(R.string.pinned), tint = Color.White, modifier = Modifier.size(13.dp))
            }
        }
        Text(
            c.title,
            color = if (playing) Ytm.accentOnDark else Color.White,
            fontSize = 12.5.sp,
            lineHeight = 1.15.em,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 8.dp, bottom = 9.dp),
        )
    }
}

@Composable
private fun AllTile(modifier: Modifier, onClick: () -> Unit) {
    val shape = Ytm.corners.card(20)
    Box(
        modifier.clip(shape).background(Ytm.accentSoft).then(if (LocalSpec.current.style == LookStyle.Material) Modifier else Modifier.border(1.dp, Ytm.line, shape)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.ListMusic, contentDescription = null, tint = Ytm.accentText, modifier = Modifier.padding(bottom = 14.dp).size(30.dp))
        Text(
            stringResource(R.string.filter_all), color = Ytm.text.copy(alpha = 0.9f), fontSize = 12.5.sp, lineHeight = 1.15.em,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 9.dp),
        )
    }
}

@Composable
private fun ShuffleTile(modifier: Modifier, onClick: () -> Unit) {
    val shape = Ytm.corners.card(20)
    Box(
        modifier.clip(shape).background(Ytm.accentSoft).then(if (LocalSpec.current.style == LookStyle.Material) Modifier else Modifier.border(1.dp, Ytm.line, shape)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Shuffle, contentDescription = null, tint = Ytm.accentText, modifier = Modifier.padding(bottom = 14.dp).size(30.dp))
        Text(
            stringResource(R.string.shuffle_all), color = Ytm.text.copy(alpha = 0.9f), fontSize = 12.5.sp, lineHeight = 1.15.em,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 9.dp),
        )
    }
}
