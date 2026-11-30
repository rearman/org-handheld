package com.rearman.orgpalm

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

private class CenterHolder(var saved: Int?)

// A list's state that keeps the item at the center of the list across a rotation. [initial], the index
// of an item, is centered when the list is first shown.
@Composable
fun rememberCenteredListState(initial: Int? = null): LazyListState {
	val state = rememberLazyListState()
	val holder = rememberSaveable(
		saver = Saver<CenterHolder, Int>(
			save = { h ->
				val info = state.layoutInfo
				if (info.visibleItemsInfo.isNotEmpty()) {
					val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
					info.visibleItemsInfo.firstOrNull { it.offset <= mid && mid < it.offset + it.size }?.index ?: h.saved
				} else {
					h.saved
				}
			},
			restore = { CenterHolder(it) },
		),
	) { CenterHolder(initial) }
	LaunchedEffect(state) {
		val target = holder.saved ?: return@LaunchedEffect
		// The list must be laid out once ere an item's size is known.
		snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
		state.scrollToItem(target)
		val item = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
		if (item != null) {
			val mid = (state.layoutInfo.viewportStartOffset + state.layoutInfo.viewportEndOffset) / 2
			state.scrollBy((item.offset + item.size / 2 - mid).toFloat())
		}
		holder.saved = null
	}
	return state
}

// A scroll's state that keeps the point at the center of its viewport across a rotation; it opens w/
// [initialTop] at the top.
@Composable
fun rememberCenteredScrollState(initialTop: Int = 0): ScrollState {
	val state = rememberScrollState(initialTop)
	val holder = rememberSaveable(
		saver = Saver<CenterHolder, Int>(
			save = { h ->
				if (state.viewportSize > 0) state.value + state.viewportSize / 2 else h.saved
			},
			restore = { CenterHolder(it) },
		),
	) { CenterHolder(null) }
	LaunchedEffect(state) {
		val target = holder.saved ?: return@LaunchedEffect
		snapshotFlow { state.viewportSize }.first { it > 0 }
		state.scrollTo(target - state.viewportSize / 2)
		holder.saved = null
	}
	return state
}
