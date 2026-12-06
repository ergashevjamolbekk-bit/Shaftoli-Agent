package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

object CreatorContactInfo {
    const val PHONE = "+998945469798"
    const val EMAIL = "ergashevjamolbekk@gmail.com"
    const val INSTAGRAM_URL = "https://www.instagram.com/jamolbek_ergashev?dmpr=MXcwZGs3OHVpcGU5aQ=="
    const val TELEGRAM_DISPLAY = "t.me/imgui_best"
    const val TELEGRAM_URL = "https://t.me/imgui_best"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorContactMenuSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("creator_contact_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                )
                            )
                        )
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Muallif bilan aloqa",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Taklif, savol yoki hamkorlik uchun bog'laning",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            CreatorContactRowCard(
                icon = Icons.Default.Call,
                accentColor = MaterialTheme.colorScheme.primary,
                label = "Telefon raqam",
                value = CreatorContactInfo.PHONE,
                testTag = "contact_phone_card",
                onOpen = {
                    launchIntent(
                        context,
                        Intent(Intent.ACTION_DIAL, Uri.parse("tel:${CreatorContactInfo.PHONE}")),
                        "Qo'ng'iroq ilovasini ochib bo'lmadi",
                    )
                },
                onCopy = {
                    copyToClipboard(context, "Telefon", CreatorContactInfo.PHONE)
                },
            )

            CreatorContactRowCard(
                icon = Icons.Default.Email,
                accentColor = MaterialTheme.colorScheme.secondary,
                label = "Email",
                value = CreatorContactInfo.EMAIL,
                testTag = "contact_email_card",
                onOpen = {
                    launchIntent(
                        context,
                        Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${CreatorContactInfo.EMAIL}")),
                        "Email ilovasini ochib bo'lmadi",
                    )
                },
                onCopy = {
                    copyToClipboard(context, "Email", CreatorContactInfo.EMAIL)
                },
            )

            CreatorContactRowCard(
                icon = Icons.Default.CameraAlt,
                accentColor = MaterialTheme.colorScheme.tertiary,
                label = "Instagram",
                value = "@jamolbek_ergashev",
                subValue = CreatorContactInfo.INSTAGRAM_URL,
                testTag = "contact_instagram_card",
                onOpen = {
                    launchWithAppFallback(
                        context = context,
                        primary = Intent(Intent.ACTION_VIEW, Uri.parse(CreatorContactInfo.INSTAGRAM_URL))
                            .setPackage("com.instagram.android"),
                        fallback = Intent(Intent.ACTION_VIEW, Uri.parse(CreatorContactInfo.INSTAGRAM_URL)),
                        errorMsg = "Instagram havolasini ochib bo'lmadi",
                    )
                },
                onCopy = {
                    copyToClipboard(context, "Instagram", CreatorContactInfo.INSTAGRAM_URL)
                },
            )

            CreatorContactRowCard(
                icon = Icons.AutoMirrored.Filled.Send,
                accentColor = MaterialTheme.colorScheme.primary,
                label = "Telegram",
                value = CreatorContactInfo.TELEGRAM_DISPLAY,
                subValue = CreatorContactInfo.TELEGRAM_URL,
                testTag = "contact_telegram_card",
                onOpen = {
                    launchWithAppFallback(
                        context = context,
                        primary = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=imgui_best")),
                        fallback = Intent(Intent.ACTION_VIEW, Uri.parse(CreatorContactInfo.TELEGRAM_URL)),
                        errorMsg = "Telegram havolasini ochib bo'lmadi",
                    )
                },
                onCopy = {
                    copyToClipboard(context, "Telegram", CreatorContactInfo.TELEGRAM_DISPLAY)
                },
            )

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun CreatorContactRowCard(
    icon: ImageVector,
    accentColor: Color,
    label: String,
    value: String,
    subValue: String? = null,
    testTag: String,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subValue.isNullOrBlank()) {
                    Text(
                        text = subValue,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onCopy,
                modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "$label nusxalash",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "$label ochish",
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun launchIntent(context: Context, intent: Intent, errorMsg: String) {
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(context, errorMsg, Toast.LENGTH_SHORT).show()
    }
}

private fun launchWithAppFallback(
    context: Context,
    primary: Intent,
    fallback: Intent,
    errorMsg: String,
) {
    runCatching {
        context.startActivity(primary)
    }.onFailure {
        launchIntent(context, fallback, errorMsg)
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label nusxalandi: $text", Toast.LENGTH_SHORT).show()
}
