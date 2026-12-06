package com.example.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContactPhone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.model.UserProfile
import com.example.model.WeatherInfo
import com.example.model.WorkspaceNote
import com.example.ui.components.CreatorContactMenuSheet
import com.example.viewmodel.FirestoreState
import com.google.android.gms.location.LocationServices
import com.google.firebase.auth.FirebaseUser

@Composable
fun WeatherAndProfileScreen(
    firebaseUser: FirebaseUser,
    profileState: FirestoreState<UserProfile?>,
    notesState: FirestoreState<List<WorkspaceNote>>,
    weatherInfo: WeatherInfo?,
    isWeatherLoading: Boolean,
    weatherError: String?,
    workspaceConnected: Boolean,
    onLoadWeatherCity: (String) -> Unit,
    onLoadWeatherCoords: (Double, Double) -> Unit,
    onAskWeatherAdvice: (WeatherInfo) -> Unit,
    onUpdatePreferences: (city: String, language: String) -> Unit,
    onConnectWorkspace: () -> Unit,
    onDeleteNote: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val profile = (profileState as? FirestoreState.Success)?.data
    val notes = (notesState as? FirestoreState.Success)?.data.orEmpty()

    var showCityDialog by remember { mutableStateOf(false) }
    var showCreatorMenu by remember { mutableStateOf(false) }
    var cityInput by remember(profile?.preferredCity) {
        mutableStateOf(profile?.preferredCity ?: "Tashkent")
    }
    var locationDeniedNote by remember { mutableStateOf<String?>(null) }

    CreatorContactMenuSheet(
        visible = showCreatorMenu,
        onDismiss = { showCreatorMenu = false },
    )

    val fusedLocationClient = remember {
        LocationServices.getFusedLocationProviderClient(context)
    }

    @SuppressLint("MissingPermission")
    fun fetchGpsLocation() {
        fusedLocationClient.lastLocation
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    locationDeniedNote = null
                    onLoadWeatherCoords(loc.latitude, loc.longitude)
                } else {
                    locationDeniedNote = "GPS joylashuvi topilmadi. Shahar nomini kiriting."
                }
            }
            .addOnFailureListener {
                locationDeniedNote = "Joylashuvni aniqlab bo'lmadi."
            }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            fetchGpsLocation()
        } else {
            locationDeniedNote = "Joylashuv ruxsati berilmadi. Shahar nomini tanlang."
        }
    }

    if (showCityDialog) {
        AlertDialog(
            onDismissRequest = { showCityDialog = false },
            title = { Text("Shahar nomini kiriting") },
            text = {
                OutlinedTextField(
                    value = cityInput,
                    onValueChange = { cityInput = it },
                    label = { Text("Shahar (masalan: Tashkent, Samarkand, London)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCityDialog = false
                        val lang = profile?.preferredLanguage ?: "uz"
                        onUpdatePreferences(cityInput, lang)
                    }
                ) { Text("Saqlash") }
            },
            dismissButton = {
                TextButton(onClick = { showCityDialog = false }) { Text("Bekor qilish") }
            },
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 820.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Weather Section
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f),
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                                )
                            )
                        )
                        .padding(20.dp)
                ) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = weatherInfo?.cityName ?: profile?.preferredCity ?: "Tashkent",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (!weatherInfo?.country.isNullOrBlank()) {
                                    Text(
                                        text = weatherInfo?.country.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IconButton(
                                    onClick = { showCityDialog = true },
                                    modifier = Modifier.testTag("change_city_button"),
                                ) {
                                    Icon(Icons.Default.LocationCity, contentDescription = "Shaharni o'zgartirish")
                                }
                                IconButton(
                                    onClick = {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            fetchGpsLocation()
                                        } else {
                                            locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                        }
                                    },
                                    modifier = Modifier.testTag("gps_weather_button"),
                                ) {
                                    Icon(Icons.Default.MyLocation, contentDescription = "GPS ob-havo")
                                }
                            }
                        }

                        if (locationDeniedNote != null) {
                            Text(
                                text = locationDeniedNote.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        if (isWeatherLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(30.dp))
                        } else if (weatherError != null) {
                            Text(
                                text = weatherError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = { onLoadWeatherCity(profile?.preferredCity ?: "Tashkent") }) {
                                Text("Qayta yuklash")
                            }
                        } else if (weatherInfo != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.WbSunny,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(44.dp),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "${weatherInfo.temperatureC.toInt()}°C",
                                            style = MaterialTheme.typography.displaySmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = "${weatherInfo.conditionText} • His qilinishi ${weatherInfo.feelsLikeC.toInt()}°C",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.WaterDrop, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Namlik: ${weatherInfo.humidityPercent}%", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Air, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Shamol: ${weatherInfo.windKmh} km/s", style = MaterialTheme.typography.bodySmall)
                                }
                            }

                            if (weatherInfo.dailyForecast.isNotEmpty()) {
                                Spacer(Modifier.height(14.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    weatherInfo.dailyForecast.take(4).forEach { day ->
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(8.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                Text(
                                                    text = day.date.takeLast(5),
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    text = "${day.maxTempC.toInt()}°/${day.minTempC.toInt()}°",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            FilledTonalButton(
                                onClick = { onAskWeatherAdvice(weatherInfo) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("AI dan ob-havo bo'yicha maslahat olish")
                            }
                        }
                    }
                }
            }
        }

        // Profile & Language Settings Card
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val photoUrl = firebaseUser.photoUrl?.toString() ?: profile?.photoUrl
                        if (!photoUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = photoUrl,
                                contentDescription = "Profil rasmi",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape),
                            )
                        } else {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(52.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = (firebaseUser.displayName ?: "U").take(1).uppercase(),
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = firebaseUser.displayName ?: profile?.displayName ?: "Google Foydalanuvchi",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = firebaseUser.email ?: profile?.email ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "AI javob tili",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    val currentLang = profile?.preferredLanguage ?: "uz"
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("uz" to "O'zbekcha", "en" to "English", "ru" to "Русский").forEach { (code, label) ->
                            FilterChip(
                                selected = currentLang == code,
                                onClick = {
                                    onUpdatePreferences(profile?.preferredCity ?: "Tashkent", code)
                                },
                                label = { Text(label) },
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!workspaceConnected) {
                            Button(
                                onClick = onConnectWorkspace,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Workspace ulash")
                            }
                        }
                        OutlinedButton(
                            onClick = onSignOut,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sign_out_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Chiqish")
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = { showCreatorMenu = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_creator_menu_button"),
                    ) {
                        Icon(Icons.Default.ContactPhone, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Muallif bilan aloqa (Menyu)")
                    }
                }
            }
        }

        // Saved Notes Section Header
        item {
            Text(
                text = "Saqlangan AI xulosalari (${notes.size})",
                style = MaterialTheme.typography.titleLarge,
            )
        }

        if (notes.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(
                        text = "AI suhbatlari, Drive fayl tahlillari yoki tarjima qilingan xatlarni saqlasangiz, shu yerda ko'rinadi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }
        } else {
            items(notes, key = { it.id }) { note ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = note.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = note.sourceType.uppercase() + (note.sourceRef?.let { " • $it" } ?: ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            IconButton(onClick = { onDeleteNote(note.id) }) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "O'chirish",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = note.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
