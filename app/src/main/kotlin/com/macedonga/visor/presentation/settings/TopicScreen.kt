package com.macedonga.visor.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.DEFAULT_ALBUM
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.settings.VisorToggle
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.PillsRow
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.TextSheet
import com.macedonga.visor.presentation.components.ToggleRow
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.rememberOnResume
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.features.featureSection
import com.macedonga.visor.presentation.gallery.rememberPlacesAsk
import com.macedonga.visor.presentation.navigation.AutoCaptureKey
import com.macedonga.visor.presentation.navigation.BatteryKey
import com.macedonga.visor.presentation.navigation.NotifyAppsKey
import com.macedonga.visor.presentation.navigation.RemindersKey
import com.macedonga.visor.presentation.navigation.VoiceNotesKey
import com.macedonga.visor.presentation.settings.components.GlassesRow
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.settings.components.VisorToggleRow
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.wifiIsOn

/** One topic: Visor's own part of it first where it has one, then the glasses' settings by section. */
@Composable
fun TopicScreen(name: String, open: (NavKey) -> Unit, model: TopicViewModel = hiltViewModel()) {
    val topic = Topic.valueOf(name)
    val known = model.map.specs.keys
    val product by model.product.collectAsStateWithLifecycle()
    SettingsPage(stringResource(topic.title)) {
        when (topic) {
            Topic.NOTIFICATIONS -> item(key = "visor") {
                val on by model.notificationsOn.collectAsStateWithLifecycle()
                val muted by model.mutedApps.collectAsStateWithLifecycle()
                Rows(
                    { VisorToggleRow(model.toggle("notifications")!!) },
                    if (on) row { VisorToggleRow(model.toggle("notifications_locked")!!) } else null,
                    if (on) row {
                        ValueRow(
                            stringResource(R.string.notify_apps_title),
                            if (muted.isEmpty()) stringResource(R.string.sum_notify_all) else pluralStringResource(R.plurals.sum_notify_muted, muted.size, muted.size),
                            onClick = { open(NotifyAppsKey) },
                        )
                    } else null,
                )
            }
            Topic.CAMERA -> item(key = "visor") {
                Rows(
                    { VisorToggleRow(model.toggle("phone_steady")!!) },
                    { ValueRow(stringResource(R.string.autocapture_title), null, onClick = { open(AutoCaptureKey) }) },
                )
            }
            Topic.META_AI -> item(key = "visor") {
                Rows(
                    { ValueRow(stringResource(R.string.reminders_title), null, onClick = { open(RemindersKey) }) },
                    { ValueRow(stringResource(R.string.notes_title), null, onClick = { open(VoiceNotesKey) }) },
                )
            }
            Topic.WEAR -> item(key = "visor") { Rows({ ValueRow(stringResource(R.string.battery_title), null, onClick = { open(BatteryKey) }) }) }
            Topic.PHOTOS -> item(key = "visor") {
                val mode by model.importMode.collectAsStateWithLifecycle()
                val photos by model.photosAlbum.collectAsStateWithLifecycle()
                val videos by model.videosAlbum.collectAsStateWithLifecycle()
                val moving by model.albumsMoving.collectAsStateWithLifecycle()
                val together by model.albumsTogether.collectAsStateWithLifecycle()
                PhotosPart(PhotosUi(mode, photos, videos, moving, together), model.toggle("keep_on_glasses"), model)
            }
            Topic.BAND -> item(key = "visor") { BandPart() }
            else -> Unit
        }
        // Hearing is nothing but features, so they need no heading of their own there.
        featureSection(topic, open, heading = topic != Topic.HEARING)
        for ((i, section) in topic.sections.withIndex()) {
            // Rows the Meta app keeps for other glasses are left to Advanced.
            val keys = section.second.filter { it in known && model.map.spec(it).offeredOn(product) }
            if (keys.isEmpty()) continue
            item(key = "section-$i") {
                Column {
                    val heading = section.first
                    if (heading != null) SectionLabel(stringResource(heading))
                    Rows(keys) { GlassesRow(it) }
                }
            }
        }
    }
}

/** How photos come over, the albums, and whether the phone notes where they were taken. */
@Composable
private fun PhotosPart(ui: PhotosUi, keepOnGlasses: VisorToggle?, model: PhotosActions) {
    val context = LocalContext.current
    val mode = ui.mode
    val (places, askPlaces) = rememberPlacesAsk()
    val wifi by rememberOnResume { context.wifiIsOn() }
    var renaming by remember { mutableStateOf<Album?>(null) }
    val (_, photosAlbum, videosAlbum, moving, together) = ui
    Column {
        Rows({
            PillsRow(
                stringResource(R.string.import_title), AutoImport.entries.map { it to stringResource(it.title) }, mode, model::setImportMode,
                problem = stringResource(R.string.import_problem_wifi_off).takeIf { mode != AutoImport.OFF && !wifi },
            )
        }, { keepOnGlasses?.let { VisorToggleRow(it) } })
        SectionLabel(stringResource(R.string.section_album))
        Rows(
            row { ToggleRow(stringResource(R.string.album_together), together, model::setAlbumsTogether) },
            row { ValueRow(albumTitle(Album.PHOTOS, together), photosAlbum, onClick = { renaming = Album.PHOTOS }, busy = moving > 0) },
            if (together) null else row { ValueRow(albumTitle(Album.VIDEOS, together), videosAlbum, onClick = { renaming = Album.VIDEOS }, busy = moving > 0) },
        )
        SectionLabel(stringResource(R.string.section_places))
        Rows({
            RowFrame(stringResource(R.string.places_title), onClick = null) {
                if (places) {
                    Icon(VisorIcons.Check, stringResource(R.string.access_allowed), Modifier.padding(start = 12.dp).size(20.dp), tint = Visor.colors.textSecondary)
                } else {
                    ActionPill(stringResource(R.string.allow), askPlaces, modifier = Modifier.padding(start = 12.dp))
                }
            }
        })
        renaming?.let { album ->
            TextSheet(
                albumTitle(album, together),
                if (album == Album.VIDEOS) videosAlbum else photosAlbum,
                onSave = if (album == Album.VIDEOS) model::setVideosAlbum else model::setPhotosAlbum,
                onDismiss = { renaming = null },
                hint = DEFAULT_ALBUM,
            )
        }
    }
}

private enum class Album { PHOTOS, VIDEOS }

@Composable
private fun albumTitle(album: Album, together: Boolean) = stringResource(
    when {
        album == Album.VIDEOS -> R.string.album_videos
        together -> R.string.album_both
        else -> R.string.album_photos
    },
)
