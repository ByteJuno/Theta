package io.github.bytejuno.thetacore.ui.theme

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.R
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Backup
import top.yukonga.miuix.kmp.icon.symbol.BackupData
import top.yukonga.miuix.kmp.icon.symbol.Camera1
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Compass
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.FolderFill
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.Menu
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.Photos
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.Profile
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.ScheduleManagement
import top.yukonga.miuix.kmp.icon.symbol.ScreenCasting
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Security1
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Speaker
import top.yukonga.miuix.kmp.icon.symbol.Theme
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.icon.symbol.Wallpaper
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

/** Resolves interface glyphs for both styles. Unmapped artwork and directional vectors are kept as-is. */
@Composable
internal fun thetaIconPainter(@DrawableRes id: Int): Painter {
    if (!LocalThetaThemeTokens.current.hyper) return painterResource(id)
    val symbol = when (id) {
        R.drawable.ic_chat_attach -> MiuixIcons.Symbol.Add
        R.drawable.ic_chat_camera -> MiuixIcons.Symbol.Camera1
        R.drawable.ic_chat_check -> MiuixIcons.Symbol.Ok
        R.drawable.ic_chat_chevron_down -> MiuixIcons.Symbol.ExpandMore1
        R.drawable.ic_chat_copied -> MiuixIcons.Symbol.Ok
        R.drawable.ic_chat_copy -> MiuixIcons.Symbol.Copy
        R.drawable.ic_chat_delete -> MiuixIcons.Symbol.Delete
        R.drawable.ic_chat_edit -> MiuixIcons.Symbol.Edit
        R.drawable.ic_chat_file -> MiuixIcons.Symbol.File
        R.drawable.ic_chat_gallery -> MiuixIcons.Symbol.Photos
        R.drawable.ic_chat_menu -> MiuixIcons.Symbol.Menu
        R.drawable.ic_chat_model -> MiuixIcons.Symbol.Layers
        R.drawable.ic_chat_new -> MiuixIcons.Symbol.Add
        R.drawable.ic_chat_refresh -> MiuixIcons.Symbol.Refresh
        R.drawable.ic_chat_remove_image -> MiuixIcons.Symbol.Close1
        R.drawable.ic_chat_search -> MiuixIcons.Symbol.Search
        R.drawable.ic_chat_send -> MiuixIcons.Symbol.Send
        R.drawable.ic_chat_speaker -> MiuixIcons.Symbol.Speaker
        R.drawable.ic_drawer_settings -> MiuixIcons.Symbol.Settings
        R.drawable.ic_floating_close -> MiuixIcons.Symbol.Close1
        R.drawable.ic_project_closed -> MiuixIcons.Symbol.Folder
        R.drawable.ic_project_open -> MiuixIcons.Symbol.FolderFill
        R.drawable.ic_session_groups -> MiuixIcons.Symbol.Folder
        R.drawable.ic_session_more -> MiuixIcons.Symbol.More
        R.drawable.ic_session_pin -> MiuixIcons.Symbol.Pin
        R.drawable.ic_settings_appearance -> MiuixIcons.Symbol.Theme
        R.drawable.ic_settings_automation -> MiuixIcons.Symbol.ScheduleManagement
        R.drawable.ic_settings_background -> MiuixIcons.Symbol.Wallpaper
        R.drawable.ic_settings_backup -> MiuixIcons.Symbol.Backup
        R.drawable.ic_settings_device -> MiuixIcons.Symbol.Phone
        R.drawable.ic_settings_identities -> MiuixIcons.Symbol.Contacts
        R.drawable.ic_settings_language -> MiuixIcons.Symbol.Translate
        R.drawable.ic_settings_memory -> MiuixIcons.Symbol.MemoryFunction
        R.drawable.ic_settings_models -> MiuixIcons.Symbol.Processor
        R.drawable.ic_settings_overlay -> MiuixIcons.Symbol.SmallWindow
        R.drawable.ic_settings_persona -> MiuixIcons.Symbol.Profile
        R.drawable.ic_settings_remote -> MiuixIcons.Symbol.ScreenCasting
        R.drawable.ic_settings_safety -> MiuixIcons.Symbol.Security1
        R.drawable.ic_settings_usage -> MiuixIcons.Symbol.DigitalStatistics
        R.drawable.ic_settings_web -> MiuixIcons.Symbol.Compass
        R.drawable.ic_settings_workspace -> MiuixIcons.Symbol.Document
        R.drawable.ic_task_archive -> MiuixIcons.Symbol.BackupData
        R.drawable.ic_visibility -> MiuixIcons.Symbol.Show
        R.drawable.ic_visibility_off -> MiuixIcons.Symbol.Hide
        R.drawable.ic_voice_mic -> MiuixIcons.Symbol.Mic
        else -> null
    }
    return if (symbol == null) painterResource(id) else rememberSymbolPainter(symbol)
}
