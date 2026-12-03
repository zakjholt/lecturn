package com.zakjholt.lecturn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.zakjholt.lecturn.ui.theme.NewsreaderText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.zakjholt.lecturn.grimmory.RemoteImage
import java.io.File
import kotlin.math.abs

private val CoverShape = RoundedCornerShape(6.dp)

private val Palettes = listOf(
    Color(0xFF1F3A3D) to Color(0xFF3E6B6E),
    Color(0xFF5B2333) to Color(0xFF8C3B50),
    Color(0xFF2E3A59) to Color(0xFF4F6190),
    Color(0xFF4A3B23) to Color(0xFF7D6439),
    Color(0xFF2F4A2B) to Color(0xFF557F4E),
    Color(0xFF3B2B4F) to Color(0xFF66508A),
)

/** A typographic stand-in for books without cover art. */
@Composable
fun PlaceholderCover(title: String, author: String, modifier: Modifier = Modifier) {
    val (a, b) = Palettes[abs(title.hashCode()) % Palettes.size]
    Box(
        modifier
            .background(Brush.verticalGradient(listOf(b, a)))
            .padding(10.dp),
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.width(24.dp).height(1.dp).background(Color(0xFFE0B567)))
            Spacer(Modifier.weight(1f))
            Text(
                title,
                color = Color(0xFFFFF8EC),
                fontFamily = NewsreaderText,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            if (author.isNotBlank()) {
                Text(
                    author,
                    color = Color(0xFFE0B567),
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * Book cover with a soft shadow. Shows [localPath] if present, else loads [remote], falling back to a
 * typographic placeholder.
 */
@Composable
fun BookCover(
    title: String,
    author: String,
    modifier: Modifier = Modifier,
    localPath: String? = null,
    remote: RemoteImage? = null,
    remoteUrl: String? = null,
    authorization: String? = null,
) {
    val context = LocalContext.current
    var failed by remember(localPath, remote, remoteUrl) { mutableStateOf(false) }
    val model: Any? = remember(localPath, remote, remoteUrl, authorization) {
        when {
            localPath != null && File(localPath).exists() -> File(localPath)
            remote != null -> ImageRequest.Builder(context)
                .data(remote.url)
                .memoryCacheKey(remote.cacheKey)
                .diskCacheKey(remote.cacheKey)
                .apply { remote.authorization?.let { addHeader("Authorization", it) } }
                .build()
            remoteUrl != null -> ImageRequest.Builder(context)
                .data(remoteUrl)
                .apply { authorization?.let { addHeader("Authorization", it) } }
                .build()
            else -> null
        }
    }
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .shadow(4.dp, CoverShape)
            .clip(CoverShape)
            .border(0.5.dp, Color.Black.copy(alpha = 0.08f), CoverShape),
    ) {
        PlaceholderCover(title, author, Modifier.fillMaxSize())
        if (model != null && !failed) {
            AsyncImage(
                model = model,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun ThinProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    track: Color = MaterialTheme.colorScheme.outlineVariant,
    fill: Color = MaterialTheme.colorScheme.secondary,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(track),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(3.dp)
                .background(fill),
        )
    }
}
