package com.diviora.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.diviora.music.container
import com.diviora.music.core.catalog.PlatformLinks
import com.diviora.music.ui.UiEvents
import com.diviora.music.ui.openInPlatformApp
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView

/**
 * Old entry point (notifications, links): YouTube/Spotify/SoundCloud now play inside Now playing, in the same player
 * block as everything else. This just starts the item and hands over.
 */
@Composable
fun EmbedPlayerScreen(nav: NavHostController, mediaId: Long) {
    val c = LocalContext.current.container
    androidx.compose.runtime.LaunchedEffect(mediaId) {
        c.db.media().get(mediaId)?.let { c.player.playItems(listOf(it)) }
        nav.popBackStack()
    }
}

/**
 * The platform's official player, shown in the shared player block. Platform terms require on-screen playback
 * (no background or locked-screen play, no ad removal). [onEnded] lets the list continue after a YouTube video.
 */
@Composable
fun PlatformEmbed(uri: String, onEnded: () -> Unit, modifier: Modifier = Modifier) {
    val embed = remember(uri) { PlatformLinks.embedFor(uri) }
    if (embed == null) { Text("This link can't be embedded.", modifier); return }
    androidx.compose.runtime.key(uri) {
        if (embed.platform == "YouTube") YouTubeEmbed(embed.id, onEnded, modifier)
        else WebEmbed(embed.embedUrl, tall = embed.kind != "track", modifier)
    }
}

/** On-screen note under an embedded player. */
fun embedNote(uri: String): String = when (PlatformLinks.embedFor(uri)?.platform) {
    "YouTube" -> "YouTube's official player: plays only while it is on screen (or in picture-in-picture)."
    "Spotify" -> "Spotify's official player: 30-second previews unless you're signed in inside it. Full tracks: ↗ Open in Spotify."
    null -> ""
    else -> "Official ${PlatformLinks.embedFor(uri)?.platform} player (on screen only)."
}

@Composable
private fun YouTubeEmbed(videoId: String, onEnded: () -> Unit, modifier: Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ended = androidx.compose.runtime.rememberUpdatedState(onEnded)
    AndroidView(
        modifier = modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
        factory = { ctx ->
            YouTubePlayerView(ctx).apply {
                lifecycle.addObserver(this)
                addYouTubePlayerListener(object : AbstractYouTubePlayerListener() {
                    override fun onReady(youTubePlayer: YouTubePlayer) { youTubePlayer.loadVideo(videoId, 0f) }
                    override fun onStateChange(youTubePlayer: YouTubePlayer,
                        state: com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerState) {
                        if (state == com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerState.ENDED) ended.value()
                    }
                })
            }
        },
        onRelease = { lifecycle.removeObserver(it); it.release() },
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebEmbed(url: String, tall: Boolean, modifier: Modifier) {
    AndroidView(
        modifier = modifier.fillMaxWidth().height(if (tall) 420.dp else 180.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                webViewClient = WebViewClient()
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                loadUrl(url)
            }
        },
        onRelease = { it.stopLoading(); it.destroy() },
    )
}
