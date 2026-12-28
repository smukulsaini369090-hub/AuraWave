/**
 * AuraWave — GPL-3.0 Licensed Open-Source Android Audio Player
 * Built upon open-source GPL-3.0 foundations.
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.shared.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.settings.settingsRowContainerColor
import com.aurawave.shared.ui.theme.ComponentShapes
import com.aurawave.shared.BuildConfig
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.app_name
import com.aurawave.shared.generated.resources.back
import com.aurawave.shared.generated.resources.build_type_debug
import com.aurawave.shared.generated.resources.build_type_release
import com.aurawave.shared.generated.resources.devmode_already_active
import com.aurawave.shared.generated.resources.devtools_enabled
import com.aurawave.shared.generated.resources.logo_foreground
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.ui.components.CollapsingTopAppBar
import com.aurawave.shared.ui.components.images.AsyncImage
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.utils.toPolygonShape
import com.aurawave.shared.ui.utils.verticalScrollWithDrag
import com.aurawave.shared.utils.getAppArchitecture
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    logo: Painter,
    modifier: Modifier = Modifier,
    appName: String = "",
    version: String = BuildConfig.APP_VERSION,
    architecture: String = remember { getAppArchitecture().uppercase() },
    isDebug: Boolean = BuildConfig.DEBUG,
    colorScheme: ColorScheme = MaterialTheme.colorScheme,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    bottomInset: Dp = 0.dp,
    onNavigateBack: (() -> Unit)? = null,
    onOpenCommunityLink: ((AboutCommunityLink) -> Unit)? = null,
    onDevtoolsUnlocked: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onPlayFavoriteSong: ((videoId: String) -> Unit)? = null,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var logoClickCount by rememberSaveable { mutableIntStateOf(0) }
    var devtoolsUnlocked by remember { mutableStateOf(Settings.shared.devtoolsUnlocked) }
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val text = rememberAboutScreenText()
    val devtoolsEnabledMessage = stringResource(Res.string.devtools_enabled)
    val devmodeAlreadyActiveMessage = stringResource(Res.string.devmode_already_active)
    val uriHandler = LocalUriHandler.current
    var selectedContributor by remember { mutableStateOf<AboutContributor?>(null) }
    var showLicensesSheet by remember { mutableStateOf(false) }
    val watermarkPainter = painterResource(Res.drawable.logo_foreground)
    val openCommunityLink =
        onOpenCommunityLink ?: { link: AboutCommunityLink ->
            runCatching { uriHandler.openUri(link.url) }.onFailure { }
            Unit
        }

    fun handleLogoClick() {
        if (devtoolsUnlocked) {
            coroutineScope.launch { snackbarHostState.showSnackbar(devmodeAlreadyActiveMessage) }
        } else if (++logoClickCount >= 3) {
            logoClickCount = 0
            devtoolsUnlocked = true
            Settings.shared.devtoolsUnlocked = true
            onDevtoolsUnlocked()
            coroutineScope.launch { snackbarHostState.showSnackbar(devtoolsEnabledMessage) }
        }
    }

    Scaffold(
        modifier =
            if (onNavigateBack != null) {
                modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
            } else {
                modifier
            },
        containerColor = if (onNavigateBack == null) Color.Transparent else colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (onNavigateBack != null) {
                CollapsingTopAppBar(
                    title = text.title,
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                AuraWaveIcons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(Res.string.back),
                            )
                        }
                    },
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = colorScheme.surface,
                            scrolledContainerColor = colorScheme.surfaceContainerHigh,
                        ),
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = bottomInset),
            )
        },
    ) { paddingValues ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScrollWithDrag(rememberScrollState())
                    .padding(contentPadding)
                    .then(if (bottomInset == 0.dp) Modifier.navigationBarsPadding() else Modifier.padding(bottom = bottomInset)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val haptics = rememberAuraWaveHaptics()
            AppHeaderCard(
                logo = logo,
                watermark = watermarkPainter,
                appName = appName,
                version = version,
                architecture = architecture,
                isDebug = isDebug,
                colorScheme = colorScheme,
                onLogoClick = {
                    haptics.perform(HapticEvent.PRESS)
                    handleLogoClick()
                },
            )

            CommunitySection(
                text = text,
                onOpenLink = openCommunityLink,
            )

            DeveloperSection(
                contributor = AboutContributors.lead,
                text = text,
                colorScheme = colorScheme,
                onContributorClick = {
                    haptics.perform(HapticEvent.PRESS)
                    selectedContributor = it
                },
            )

            Spacer(Modifier.height(4.dp))

            Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = colorScheme.settingsRowContainerColor(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable(role = Role.Button) {
                            haptics.perform(HapticEvent.PRESS)
                            showLicensesSheet = true
                        },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = AuraWaveIcons.Outlined.Description,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = text.licensesButton,
                            style = MaterialTheme.typography.titleSmall,
                            color = colorScheme.onSurface,
                        )
                        Text(
                            text = text.licensesCaption,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = AuraWaveIcons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }

    selectedContributor?.let { contributor ->
        AuthorInfoSheet(
            contributor = contributor,
            colorScheme = colorScheme,
            onDismiss = { selectedContributor = null },
            onOpenUrl = { url -> runCatching { uriHandler.openUri(url) }.onFailure { } },
        )
    }

    if (showLicensesSheet) {
        OpenSourceLicensesSheet(
            colorScheme = colorScheme,
            onDismiss = { showLicensesSheet = false },
            onOpenLink = { link ->
                showLicensesSheet = false
                openCommunityLink(link)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun contributorShape(contributor: AboutContributor): Shape =
    when (contributor.avatarShape) {
        AboutAvatarShape.COOKIE_4_SIDED -> MaterialShapes.Cookie4Sided.toPolygonShape()
        AboutAvatarShape.COOKIE_6_SIDED -> MaterialShapes.Cookie6Sided.toPolygonShape()
        AboutAvatarShape.COOKIE_9_SIDED -> MaterialShapes.Cookie9Sided.toPolygonShape()
        AboutAvatarShape.BURST -> MaterialShapes.Cookie12Sided.toPolygonShape()
        AboutAvatarShape.PUFFY_DIAMOND -> MaterialShapes.Cookie4Sided.toPolygonShape()
        AboutAvatarShape.SUNNY -> MaterialShapes.Cookie9Sided.toPolygonShape()
        AboutAvatarShape.GEM -> MaterialShapes.Cookie12Sided.toPolygonShape()
    }

@Composable
private fun AppHeaderCard(
    logo: Painter,
    watermark: Painter,
    appName: String,
    version: String,
    architecture: String,
    isDebug: Boolean,
    colorScheme: ColorScheme,
    onLogoClick: () -> Unit,
) {
    val badgeSurface =
        if (colorScheme.surfaceContainerHighest == colorScheme.background) {
            colorScheme.surfaceColorAtElevation(10.dp)
        } else {
            colorScheme.surfaceContainerHighest
        }
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = colorScheme.settingsRowContainerColor()),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .logoStripes(watermark, colorScheme.primary.copy(alpha = 0.08f))
                    .padding(horizontal = 24.dp, vertical = 28.dp),
        ) {
            Surface(
                onClick = onLogoClick,
                shape = MaterialTheme.shapes.large,
                color = colorScheme.primaryContainer,
                modifier = Modifier.size(112.dp),
            ) {
                Image(
                    painter = logo,
                    contentDescription = stringResource(Res.string.app_name),
                    colorFilter = ColorFilter.tint(colorScheme.onPrimaryContainer, BlendMode.SrcIn),
                    modifier = Modifier.padding(14.dp),
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = appName.ifBlank { stringResource(Res.string.app_name) },
                style = MaterialTheme.typography.headlineLarge,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(12.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InfoBadge(
                    version,
                    badgeSurface,
                    colorScheme.onSurfaceVariant,
                )
                InfoBadge(architecture, badgeSurface, colorScheme.onSurfaceVariant)
                InfoBadge(
                    stringResource(if (isDebug) Res.string.build_type_debug else Res.string.build_type_release),
                    colorScheme.secondaryContainer,
                    colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

private fun Modifier.logoStripes(
    logo: Painter,
    tint: Color,
): Modifier =
    drawWithCache {
        val iconSize = 20.dp.toPx()
        val columnSpacing = 36.dp.toPx()
        val rowSpacing = 56.dp.toPx()
        val colorFilter = ColorFilter.tint(tint, BlendMode.SrcIn)
        val reach = size.width + size.height
        onDrawBehind {
            clipRect {
                rotate(-45f) {
                    var row = 0
                    var y = center.y - reach
                    while (y < center.y + reach) {
                        var x = center.x - reach + if (row % 2 == 0) 0f else columnSpacing / 2
                        while (x < center.x + reach) {
                            translate(x, y) { with(logo) { draw(Size(iconSize, iconSize), colorFilter = colorFilter) } }
                            x += columnSpacing
                        }
                        y += rowSpacing
                        row++
                    }
                }
            }
        }
    }

@Composable
private fun InfoBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(shape = ComponentShapes.CardShape, color = containerColor, contentColor = contentColor) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ContributorAvatar(
    contributor: AboutContributor,
    size: Dp,
    colorScheme: ColorScheme,
) {
    val shape = contributorShape(contributor)
    Surface(
        modifier = Modifier.size(size),
        shape = shape,
        color = colorScheme.surfaceContainerHighest,
        tonalElevation = 4.dp,
    ) {
        AsyncImage(
            url = contributor.avatarUrl,
            contentDescription = null,
            shape = shape,
            error = rememberAvatarFallbackPainter(colorScheme.onSurfaceVariant),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun DeveloperSection(
    contributor: AboutContributor,
    text: AboutScreenText,
    colorScheme: ColorScheme,
    onContributorClick: (AboutContributor) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = text.developerSection,
            style = MaterialTheme.typography.titleSmall,
            color = colorScheme.primary,
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp).semantics { heading() },
        )
        Surface(
            modifier = Modifier.fillMaxWidth().clip(ComponentShapes.CardShape),
            shape = ComponentShapes.CardShape,
            color = colorScheme.settingsRowContainerColor(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onContributorClick(contributor) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ContributorAvatar(
                    contributor = contributor,
                    size = 64.dp,
                    colorScheme = colorScheme,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contributor.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = text.roleLabel(contributor.role),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = AuraWaveIcons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
