package com.ghosttunes.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghosttunes.mobile.data.repo.LibraryRepository
import com.ghosttunes.mobile.data.repo.ListeningStats
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.LocalBottomPadding
import com.ghosttunes.mobile.ui.components.Artwork
import com.ghosttunes.mobile.ui.components.Chip
import com.ghosttunes.mobile.ui.components.trackArtModel
import com.ghosttunes.mobile.data.net.ArtworkUrls
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.Space
import com.ghosttunes.mobile.ui.theme.TypeScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Your listening stats, from the plays on this phone. */
@HiltViewModel
class StatsViewModel @Inject constructor(private val library: LibraryRepository) : ViewModel() {
    private val _stats = MutableStateFlow<ListeningStats?>(null)
    val stats: StateFlow<ListeningStats?> = _stats

    /** 0 = this week, 1 = this month, 2 = all time. */
    fun load(range: Int) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val since = when (range) { 0 -> now - 7 * DAY; 1 -> now - 30 * DAY; else -> 0L }
        _stats.value = ListeningStats.compute(library.plays(), since, now)
    }

    private companion object { const val DAY = 24 * 3600_000L }
}

/** On Profile: this week at a glance; opens the full stats. */
@Composable
fun StatsCard(onOpen: () -> Unit, vm: StatsViewModel = hiltViewModel()) {
    val s by vm.stats.collectAsState()
    LaunchedEffect(Unit) { vm.load(0) }
    Row(
        Modifier
            .padding(horizontal = Space.edge)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(GT.Surface2)
            .clickable(onClick = onOpen)
            .padding(Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.BarChart, null, tint = GT.Accent, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Text("Your listening", style = TypeScale.body.copy(fontWeight = FontWeight.SemiBold), color = GT.Text)
            val st = s
            Text(
                if (st == null || st.plays == 0) "Play some music to see your stats"
                else "This week: ${st.minutes} min · ${st.plays} plays" + (st.topArtists.firstOrNull()?.let { " · top: ${it.first}" } ?: ""),
                style = TypeScale.label, color = GT.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, "Open your listening stats", tint = GT.TextSecondary)
    }
}

@Composable
fun StatsScreen(vm: StatsViewModel = hiltViewModel()) {
    val actions = LocalActions.current
    val bottom = LocalBottomPadding.current
    var range by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(range) { vm.load(range) }
    val s by vm.stats.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("Your listening", style = TypeScale.title, color = GT.Text)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottom + Space.lg)) {
            Row(Modifier.padding(horizontal = Space.edge), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Chip("This week", range == 0, { range = 0 })
                Chip("This month", range == 1, { range = 1 })
                Chip("All time", range == 2, { range = 2 })
            }
            val st = s ?: return@Column
            if (st.plays == 0) {
                Text("No plays yet in this time. Play some music and come back.", style = TypeScale.body, color = GT.TextSecondary, modifier = Modifier.padding(Space.edge))
                return@Column
            }
            // Big numbers.
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.edge, vertical = Space.md), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                BigNumber("${st.minutes}", "minutes", Modifier.weight(1f))
                BigNumber("${st.plays}", "plays", Modifier.weight(1f))
                BigNumber("${st.artists}", "artists", Modifier.weight(1f))
                BigNumber("${st.streakDays}", if (st.streakDays == 1) "day streak" else "days streak", Modifier.weight(1f))
            }
            // Your week.
            Heading("Your week")
            val peak = (st.week.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = Space.edge), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.Bottom) {
                st.week.forEach { (day, n) ->
                    Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                        if (n > 0) Text("$n", style = TypeScale.caption, color = GT.TextSecondary)
                        Box(
                            Modifier.fillMaxWidth().height((80 * n / peak).coerceAtLeast(2).dp)
                                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                .background(if (n == peak && n > 0) GT.Accent else GT.Surface3),
                        )
                        Text(day, style = TypeScale.caption, color = GT.TextSecondary)
                    }
                }
            }
            // When you listen.
            Heading("When you listen")
            val total = st.dayParts.sumOf { it.second }.coerceAtLeast(1)
            st.dayParts.forEach { (part, n) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.edge, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(part, style = TypeScale.label, color = GT.Text, modifier = Modifier.width(88.dp))
                    Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(GT.Surface3)) {
                        Box(Modifier.fillMaxWidth(n.toFloat() / total).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(GT.Accent))
                    }
                    Text("${100 * n / total}%", style = TypeScale.caption, color = GT.TextSecondary, modifier = Modifier.width(44.dp).padding(start = Space.xs))
                }
            }
            // Top songs.
            Heading("Top songs")
            st.topSongs.forEachIndexed { i, (t, n) ->
                Row(
                    Modifier.fillMaxWidth().clickable { actions.play(st.topSongs.map { it.first }, i, "Your top songs") }
                        .padding(horizontal = Space.edge, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", style = TypeScale.title, color = GT.TextSecondary, modifier = Modifier.width(28.dp))
                    Artwork(trackArtModel(t, ArtworkUrls.Size.Row), null, Modifier.size(44.dp))
                    Spacer(Modifier.width(Space.sm))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = TypeScale.body, color = GT.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, style = TypeScale.caption, color = GT.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("$n plays", style = TypeScale.caption, color = GT.TextSecondary)
                }
            }
            // Top artists.
            Heading("Top artists")
            st.topArtists.forEachIndexed { i, (name, n) ->
                Row(
                    Modifier.fillMaxWidth().clickable { actions.openArtist("", name) }.padding(horizontal = Space.edge, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", style = TypeScale.title, color = GT.TextSecondary, modifier = Modifier.width(28.dp))
                    Text(name, style = TypeScale.body, color = GT.Text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("$n plays", style = TypeScale.caption, color = GT.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = TypeScale.title, color = GT.Text, modifier = Modifier.padding(start = Space.edge, end = Space.edge, top = Space.lg, bottom = Space.sm))
}

@Composable
private fun BigNumber(value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(GT.Surface2).padding(vertical = Space.sm), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = TypeScale.title.copy(fontWeight = FontWeight.Bold), color = GT.Accent, maxLines = 1)
        Text(label, style = TypeScale.caption, color = GT.TextSecondary, maxLines = 1)
    }
}
