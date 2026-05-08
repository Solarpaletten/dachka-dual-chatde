package com.solar.dashka.presentation.translator

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.solar.dashka.BuildConfig
import com.solar.dashka.domain.model.Direction
import com.solar.dashka.domain.model.LangCode
import com.solar.dashka.domain.model.MicState
import com.solar.dashka.domain.model.PaneState
import com.solar.dashka.domain.usecase.TranslateUseCase
import com.solar.dashka.presentation.translator.components.MicButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslatorScreen(
    viewModel: TranslatorViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    /* ---- Permission launcher ---- */
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onIntent(TranslatorIntent.PermissionResult(granted))
    }

    /* ---- One-shot events from ViewModel ---- */
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                TranslatorEvent.RequestRecordAudioPermission -> {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }

    /* ---- Snackbar for errors (translation + mic) ---- */
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.onIntent(TranslatorIntent.DismissError)
        }
    }
    LaunchedEffect(state.micState) {
        if (state.micState is MicState.Error) {
            snackbarHostState.showSnackbar((state.micState as MicState.Error).message)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "🇵🇱 Dashka",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Polski ↔ Русский · v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DirectionSwitchRow(
                direction = state.direction,
                onToggle = { viewModel.onIntent(TranslatorIntent.ToggleDirection) },
            )

            InputCard(
                state = state,
                onTextChange = { viewModel.onIntent(TranslatorIntent.InputChanged(it)) },
                onClear = { viewModel.onIntent(TranslatorIntent.Clear) },
            )

            // Translate button + Mic button row.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { viewModel.onIntent(TranslatorIntent.Translate) },
                    enabled = state.inputText.isNotBlank() && !state.isTranslating,
                    modifier = Modifier.weight(1f),
                ) {
                    if (state.isTranslating) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.height(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Text("Перевод…", modifier = Modifier.padding(start = 8.dp))
                    } else {
                        Text("→ ${state.targetLangLabel()}")
                    }
                }

                MicButton(
                    state = state.micState,
                    onTap = { viewModel.onIntent(TranslatorIntent.MicTapped) },
                )
            }

            OutputCard(state = state)
        }
    }
}

@Composable
private fun DirectionSwitchRow(
    direction: Direction,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (fromFlag, toFlag, label) = when (direction) {
        Direction.RU_TO_PARTNER -> Triple("🇷🇺", "🇵🇱", "RU → PL")
        Direction.PARTNER_TO_RU -> Triple("🇵🇱", "🇷🇺", "PL → RU")
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(fromFlag, style = MaterialTheme.typography.headlineMedium)
            Text("→", style = MaterialTheme.typography.titleMedium)
            Text(toFlag, style = MaterialTheme.typography.headlineMedium)

            Spacer(Modifier.weight(1f))

            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )

            IconButton(onClick = onToggle) {
                Icon(
                    imageVector = Icons.Default.SwapHoriz,
                    contentDescription = "Поменять направление",
                )
            }
        }
    }
}

@Composable
private fun InputCard(
    state: PaneState,
    onTextChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (flag, label) = state.sourceLangFlagAndLabel()
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$flag $label",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.weight(1f))
                if (state.inputText.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text("Очистить ✕")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.inputText,
                onValueChange = onTextChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
                placeholder = {
                    Text(
                        when {
                            state.micState == MicState.Listening ->
                                "Слушаю…"
                            state.direction == Direction.RU_TO_PARTNER ->
                                "Введите текст по-русски или нажмите 🎤"
                            else ->
                                "Wprowadź tekst po polsku lub naciśnij 🎤"
                        }
                    )
                },
                supportingText = {
                    Text(
                        "${state.inputText.length} / ${TranslateUseCase.MAX_TEXT_LENGTH}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                isError = state.inputText.length > TranslateUseCase.MAX_TEXT_LENGTH,
                readOnly = state.micState is MicState.Listening,
            )
        }
    }
}

@Composable
private fun OutputCard(
    state: PaneState,
    modifier: Modifier = Modifier,
) {
    val (flag, label) = state.targetLangFlagAndLabel()
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "$flag $label",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Box(modifier = Modifier.heightIn(min = 80.dp)) {
                if (state.translatedText.isBlank()) {
                    Text(
                        "…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    )
                } else {
                    Text(
                        state.translatedText,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}

/* --- Helpers ------------------------------------------------------------- */

private fun PaneState.sourceLangFlagAndLabel(): Pair<String, String> = when (direction) {
    Direction.RU_TO_PARTNER -> LangCode.RU.flag to LangCode.RU.displayName
    Direction.PARTNER_TO_RU -> LangCode.PL.flag to LangCode.PL.displayName
}

private fun PaneState.targetLangFlagAndLabel(): Pair<String, String> = when (direction) {
    Direction.RU_TO_PARTNER -> LangCode.PL.flag to LangCode.PL.displayName
    Direction.PARTNER_TO_RU -> LangCode.RU.flag to LangCode.RU.displayName
}

private fun PaneState.targetLangLabel(): String = when (direction) {
    Direction.RU_TO_PARTNER -> LangCode.PL.displayName
    Direction.PARTNER_TO_RU -> LangCode.RU.displayName
}
