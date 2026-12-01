package com.eried.eucplanet.ui.navigator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.share_camera_allow
import com.eried.eucplanet.resources.share_camera_needed
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource

/**
 * The QR scanner's frame on both phones: a rounded square, no wider than the
 * share blocks, holding the camera (or the ask for it), and under it the note
 * for a code that is not the one wanted. Each phone fills [camera] with its
 * own preview (CameraX and ZXing on Android, AVFoundation on the iPhone).
 */
@Composable
fun QrScannerFrame(
    note: String?,
    modifier: Modifier = Modifier,
    camera: @Composable BoxScope.() -> Unit,
) {
    Column(modifier) {
        Box(
            modifier = Modifier
                .widthIn(max = shareBlockMaxWidth())
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.appColors.surfaceVariant)
                .align(Alignment.CenterHorizontally),
            contentAlignment = Alignment.Center,
            content = camera,
        )
        if (note != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.appColors.statusDanger,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The camera square's icon, alone where there is no camera to ask for. */
@Composable
fun QrCameraIcon() = Icon(
    Icons.Default.PhotoCamera,
    contentDescription = stringResource(Res.string.share_camera_needed),
    tint = MaterialTheme.appColors.textSecondary,
    modifier = Modifier.size(40.dp),
)

/** The camera square before the rider has said yes: the subject of the ask, and one button. */
@Composable
fun CameraPermissionPrompt(onAllow: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(24.dp),
    ) {
        QrCameraIcon()
        Spacer(Modifier.height(14.dp))
        OutlinedButton(
            onClick = onAllow,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.appColors.outline),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.appColors.textButton,
            ),
        ) { Text(stringResource(Res.string.share_camera_allow), maxLines = 1) }
    }
}
