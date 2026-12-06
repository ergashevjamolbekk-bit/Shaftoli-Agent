package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.viewmodel.EmailReplyDraftState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@Composable
fun EmailAiReplyDialog(
    state: EmailReplyDraftState,
    onDismiss: () -> Unit,
    onUpdateDraft: (toEmail: String?, subject: String?, replyBody: String?, instruction: String?) -> Unit,
    onRegenerate: (String) -> Unit,
    onSend: () -> Unit,
    onRequestConsent: () -> Unit,
) {
    if (!state.isOpen) return

    AlertDialog(
        onDismissRequest = { if (!state.isSending) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "AI Email Tahlil va Javob",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                state.sourceEmail?.let { src ->
                    Text(
                        text = "Kimdan: ${src.from}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (state.isGenerating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "AI xabarni tahlil qilib javob yozmoqda...",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    if (state.analysisSummary.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "AI Tahlili",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = state.analysisSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.toEmail,
                        onValueChange = { onUpdateDraft(it, null, null, null) },
                        label = { Text("Kimga") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("email_reply_to_input"),
                    )

                    OutlinedTextField(
                        value = state.subject,
                        onValueChange = { onUpdateDraft(null, it, null, null) },
                        label = { Text("Mavzu") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("email_reply_subject_input"),
                    )

                    OutlinedTextField(
                        value = state.replyBody,
                        onValueChange = { onUpdateDraft(null, null, it, null) },
                        label = { Text("Javob matni") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("email_reply_body_input"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.instruction,
                            onValueChange = { onUpdateDraft(null, null, null, it) },
                            label = { Text("AI ko'rsatma (ixtiyoriy)") },
                            placeholder = { Text("Masalan: ertaga soat 15:00 ga kelishaylik") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("email_reply_instruction_input"),
                        )
                        FilledTonalButton(
                            onClick = { onRegenerate(state.instruction) },
                            enabled = !state.isSending,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier.testTag("regenerate_email_reply_button"),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Qayta yozish", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                if (!state.error.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (state.needsReconsent) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(
                                    onClick = onRequestConsent,
                                    modifier = Modifier.testTag("email_reply_reconsent_button"),
                                ) {
                                    Text("Yuborish ruxsatini berish")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSend,
                enabled = !state.isGenerating && !state.isSending && state.replyBody.isNotBlank() && state.toEmail.isNotBlank(),
                modifier = Modifier.testTag("send_email_reply_button"),
            ) {
                if (state.isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Yuborilmoqda...")
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Yuborish")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isSending,
            ) {
                Text("Bekor qilish")
            }
        },
    )
}

@Composable
fun CreateDriveFolderDialog(
    currentFolderName: String?,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var folderName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.CreateNewFolder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Yangi papka yaratish")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (currentFolderName.isNullOrBlank()) {
                        "Joylashuv: Google Drive asosiy papkasi"
                    } else {
                        "Joylashuv: $currentFolderName ichida"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Papka nomi") },
                    placeholder = { Text("Masalan: Iqtisodiyot nazariyasi") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("drive_folder_name_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(folderName) },
                enabled = folderName.isNotBlank(),
                modifier = Modifier.testTag("confirm_create_folder_button"),
            ) {
                Text("Yaratish")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Bekor qilish")
            }
        },
    )
}

@Composable
fun CreateCalendarEventDialog(
    onDismiss: () -> Unit,
    onCreate: (summary: String, date: String, startTime: String, endTime: String, location: String?, description: String?) -> Unit,
) {
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
    val todayDate = remember { dateFmt.format(Calendar.getInstance().time) }
    val tomorrowDate = remember {
        Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }.let { dateFmt.format(it.time) }
    }
    val afterTomorrowDate = remember {
        Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 2) }.let { dateFmt.format(it.time) }
    }

    var summary by remember { mutableStateOf("") }
    var dateStr by remember { mutableStateOf(todayDate) }
    var startTime by remember { mutableStateOf("10:00") }
    var endTime by remember { mutableStateOf("11:00") }
    var location by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Event,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Yangi reja qo'shish")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    label = { Text("Reja nomi *") },
                    placeholder = { Text("Masalan: Jamoa bilan uchrashuv") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_event_summary_input"),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = dateStr == todayDate,
                        onClick = { dateStr = todayDate },
                        label = { Text("Bugun") },
                    )
                    FilterChip(
                        selected = dateStr == tomorrowDate,
                        onClick = { dateStr = tomorrowDate },
                        label = { Text("Ertaga") },
                    )
                    FilterChip(
                        selected = dateStr == afterTomorrowDate,
                        onClick = { dateStr = afterTomorrowDate },
                        label = { Text("Indinga") },
                    )
                }

                OutlinedTextField(
                    value = dateStr,
                    onValueChange = { dateStr = it },
                    label = { Text("Sana (YYYY-MM-DD)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_event_date_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = startTime,
                        onValueChange = { startTime = it },
                        label = { Text("Boshlanish (HH:MM)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("calendar_event_start_input"),
                    )
                    OutlinedTextField(
                        value = endTime,
                        onValueChange = { endTime = it },
                        label = { Text("Tugash (HH:MM)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("calendar_event_end_input"),
                    )
                }

                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Joy (ixtiyoriy)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_event_location_input"),
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Izoh (ixtiyoriy)") },
                    maxLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_event_desc_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCreate(
                        summary.trim(),
                        dateStr.trim(),
                        startTime.trim(),
                        endTime.trim(),
                        location.trim().takeIf { it.isNotBlank() },
                        description.trim().takeIf { it.isNotBlank() },
                    )
                },
                enabled = summary.isNotBlank() && dateStr.isNotBlank() && startTime.isNotBlank(),
                modifier = Modifier.testTag("confirm_create_event_button"),
            ) {
                Text("Saqlash")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Bekor qilish")
            }
        },
    )
}

@Composable
fun CreateContactDialog(
    onDismiss: () -> Unit,
    onCreate: (givenName: String, familyName: String?, phone: String?, email: String?, organization: String?) -> Unit,
) {
    var givenName by remember { mutableStateOf("") }
    var familyName by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var organization by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.PersonAdd,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Yangi kontakt qo'shish")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = givenName,
                    onValueChange = { givenName = it },
                    label = { Text("Ism *") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_first_name_input"),
                )
                OutlinedTextField(
                    value = familyName,
                    onValueChange = { familyName = it },
                    label = { Text("Familiya (ixtiyoriy)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_last_name_input"),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Telefon raqami") },
                    placeholder = { Text("+998901234567") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_phone_input"),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email manzili") },
                    placeholder = { Text("example@gmail.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_email_input"),
                )
                OutlinedTextField(
                    value = organization,
                    onValueChange = { organization = it },
                    label = { Text("Tashkilot / O'qish joyi (ixtiyoriy)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_org_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCreate(
                        givenName.trim(),
                        familyName.trim().takeIf { it.isNotBlank() },
                        phone.trim().takeIf { it.isNotBlank() },
                        email.trim().takeIf { it.isNotBlank() },
                        organization.trim().takeIf { it.isNotBlank() },
                    )
                },
                enabled = givenName.isNotBlank() || phone.isNotBlank() || email.isNotBlank(),
                modifier = Modifier.testTag("confirm_create_contact_button"),
            ) {
                Text("Saqlash")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Bekor qilish")
            }
        },
    )
}
