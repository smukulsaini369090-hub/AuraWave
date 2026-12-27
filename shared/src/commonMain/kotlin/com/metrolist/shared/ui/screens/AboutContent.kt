/**
 * AuraWave — GPL-3.0 Licensed Open-Source Android Audio Player
 * Built upon the open-source Metrolist foundation (GPL-3.0).
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.shared.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.RenderVectorGroup
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.about_action_github
import com.metrolist.shared.generated.resources.about_action_releases
import com.metrolist.shared.generated.resources.about_action_report_issue
import com.metrolist.shared.generated.resources.about_aurawave_title
import com.metrolist.shared.generated.resources.about_developer_role
import com.metrolist.shared.generated.resources.about_developer_section
import com.metrolist.shared.generated.resources.about_licenses_button
import com.metrolist.shared.generated.resources.about_licenses_caption
import com.metrolist.shared.generated.resources.about_licenses_gpl_body
import com.metrolist.shared.generated.resources.about_licenses_sheet_title
import com.metrolist.shared.generated.resources.about_licenses_upstream_attribution
import com.metrolist.shared.generated.resources.about_licenses_view_license
import com.metrolist.shared.generated.resources.about_licenses_view_upstream
import com.metrolist.shared.generated.resources.open_github_profile
import com.metrolist.shared.ui.components.ModalBottomSheet
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PlayerMenuPrimaryActions
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.icons.MetrolistIconsBrand
import org.jetbrains.compose.resources.stringResource as sharedStringResource

const val AURAWAVE_REPO_URL = "https://github.com/smukulsaini369090-hub/AuraWave"
const val AURAWAVE_RELEASES_URL = "$AURAWAVE_REPO_URL/releases"
const val AURAWAVE_ISSUES_URL = "$AURAWAVE_REPO_URL/issues"
const val AURAWAVE_LICENSE_URL = "$AURAWAVE_REPO_URL/blob/main/LICENSE"
const val AURAWAVE_UPSTREAM_URL = "https://github.com/MetrolistGroup/Metrolist"

@Composable
fun rememberAboutScreenText(): AboutScreenText =
    AboutScreenText(
        title = sharedStringResource(Res.string.about_aurawave_title),
        developerSection = sharedStringResource(Res.string.about_developer_section),
        developerRole = sharedStringResource(Res.string.about_developer_role),
        github = sharedStringResource(Res.string.about_action_github),
        releases = sharedStringResource(Res.string.about_action_releases),
        reportIssue = sharedStringResource(Res.string.about_action_report_issue),
        licensesButton = sharedStringResource(Res.string.about_licenses_button),
        licensesCaption = sharedStringResource(Res.string.about_licenses_caption),
    )

enum class AboutContributorRole {
    CREATOR,
}

enum class AboutAvatarShape {
    COOKIE_4_SIDED,
    COOKIE_6_SIDED,
    COOKIE_9_SIDED,
    BURST,
    PUFFY_DIAMOND,
    SUNNY,
    GEM,
}

data class AboutContributor(
    val name: String,
    val role: AboutContributorRole,
    val githubHandle: String? = null,
    val websiteUrl: String? = null,
    val sponsorUrl: String? = null,
    val avatarShape: AboutAvatarShape,
    val customAvatarUrl: String? = null,
    val favoriteSongVideoId: String? = null,
) {
    val avatarUrl: String =
        customAvatarUrl
            ?: githubHandle?.let { "https://github.com/$it.png" }
            ?: error("Contributor $name needs a GitHub handle or customAvatarUrl")
    val githubUrl: String? = githubHandle?.let { "https://github.com/$it" }
}

object AboutContributors {
    val lead: AboutContributor =
        AboutContributor(
            name = "Mukul Saini",
            role = AboutContributorRole.CREATOR,
            githubHandle = "smukulsaini369090-hub",
            sponsorUrl = null,
            avatarShape = AboutAvatarShape.COOKIE_9_SIDED,
        )

    // Keep upstream sponsor prompt empty in standalone AuraWave; full GPL-3.0 credit lives in Open Source Licenses.
    val all: List<AboutContributor> = emptyList()
}

enum class AboutCommunityLinkKind {
    REPOSITORY,
    RELEASES,
    ISSUES,
    LICENSE,
    UPSTREAM,
}

data class AboutCommunityLink(
    val kind: AboutCommunityLinkKind,
    val url: String,
)

val aboutCommunityLinks: List<AboutCommunityLink> =
    listOf(
        AboutCommunityLink(AboutCommunityLinkKind.REPOSITORY, AURAWAVE_REPO_URL),
        AboutCommunityLink(AboutCommunityLinkKind.RELEASES, AURAWAVE_RELEASES_URL),
        AboutCommunityLink(AboutCommunityLinkKind.ISSUES, AURAWAVE_ISSUES_URL),
    )

val aboutLicenseLink: AboutCommunityLink =
    AboutCommunityLink(AboutCommunityLinkKind.LICENSE, AURAWAVE_LICENSE_URL)

val aboutUpstreamLink: AboutCommunityLink =
    AboutCommunityLink(AboutCommunityLinkKind.UPSTREAM, AURAWAVE_UPSTREAM_URL)

data class AboutScreenText(
    val title: String,
    val developerSection: String,
    val developerRole: String,
    val github: String,
    val releases: String,
    val reportIssue: String,
    val licensesButton: String,
    val licensesCaption: String,
) {
    fun roleLabel(role: AboutContributorRole): String =
        when (role) {
            AboutContributorRole.CREATOR -> developerRole
        }

    fun communityLabel(kind: AboutCommunityLinkKind): String =
        when (kind) {
            AboutCommunityLinkKind.REPOSITORY -> github
            AboutCommunityLinkKind.RELEASES -> releases
            AboutCommunityLinkKind.ISSUES -> reportIssue
            AboutCommunityLinkKind.LICENSE -> licensesButton
            AboutCommunityLinkKind.UPSTREAM -> licensesButton
        }
}

@Composable
internal fun CommunitySection(
    text: AboutScreenText,
    onOpenLink: (AboutCommunityLink) -> Unit,
) {
    PlayerMenuPrimaryActions(
        actions =
            aboutCommunityLinks.map { link ->
                PlayerMenuAction(
                    icon =
                        when (link.kind) {
                            AboutCommunityLinkKind.REPOSITORY -> MetrolistIconsBrand.Github
                            AboutCommunityLinkKind.RELEASES -> MetrolistIcons.Outlined.NewReleases
                            AboutCommunityLinkKind.ISSUES -> MetrolistIcons.Outlined.Info
                            AboutCommunityLinkKind.LICENSE -> MetrolistIcons.Outlined.Description
                            AboutCommunityLinkKind.UPSTREAM -> MetrolistIcons.Outlined.Info
                        },
                    title = text.communityLabel(link.kind),
                    onClick = { onOpenLink(link) },
                )
            },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorInfoSheet(
    contributor: AboutContributor,
    colorScheme: ColorScheme,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val roleLabel = sharedStringResource(Res.string.about_developer_role)

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val avatarShape = contributorShape(contributor)
                AsyncImage(
                    url = contributor.avatarUrl,
                    modifier = Modifier.size(72.dp).clip(avatarShape),
                    contentDescription = contributor.name,
                    shape = avatarShape,
                    error = rememberAvatarFallbackPainter(colorScheme.onSurfaceVariant),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contributor.name,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = roleLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }

            contributor.githubUrl?.let { url ->
                Surface(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenUrl(url) },
                    shape = MaterialTheme.shapes.medium,
                    color = colorScheme.primaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = MetrolistIconsBrand.Github,
                            contentDescription = null,
                            tint = colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = sharedStringResource(Res.string.open_github_profile),
                            color = colorScheme.onPrimaryContainer,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicensesSheet(
    colorScheme: ColorScheme,
    onDismiss: () -> Unit,
    onOpenLink: (AboutCommunityLink) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = sharedStringResource(Res.string.about_licenses_sheet_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
            )
            Text(
                text = sharedStringResource(Res.string.about_licenses_gpl_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
            Text(
                text = sharedStringResource(Res.string.about_licenses_upstream_attribution),
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLink(aboutLicenseLink) },
                shape = MaterialTheme.shapes.medium,
                color = colorScheme.primaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = MetrolistIcons.Outlined.Description,
                        contentDescription = null,
                        tint = colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = sharedStringResource(Res.string.about_licenses_view_license),
                        color = colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLink(aboutUpstreamLink) },
                shape = MaterialTheme.shapes.medium,
                color = colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = MetrolistIconsBrand.Github,
                        contentDescription = null,
                        tint = colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = sharedStringResource(Res.string.about_licenses_view_upstream),
                        color = colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun rememberAvatarFallbackPainter(tint: Color): Painter {
    val icon = MetrolistIcons.Outlined.Person
    return rememberVectorPainter(
        defaultWidth = icon.defaultWidth,
        defaultHeight = icon.defaultHeight,
        viewportWidth = icon.viewportWidth,
        viewportHeight = icon.viewportHeight,
        name = icon.name,
        tintColor = tint,
        autoMirror = icon.autoMirror,
        content = { _, _ -> RenderVectorGroup(group = icon.root) },
    )
}
