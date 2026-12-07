package com.lightphone.chats.screens

import com.lightphone.chats.AppReopen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/**
 * The chat list's filter. [Favorites] is the default on every app open
 * (2026-12-07); [All] is every chat; [Network] narrows to one bridged
 * network. They're mutually exclusive choices in the Networks panel.
 */
sealed interface ListFilter {
    data object Favorites : ListFilter
    data object All : ListFilter
    data class Network(val label: String) : ListFilter
}

/**
 * The network picker (feedback pass): "Favorites", "All", then each bridged
 * account (WhatsApp, Instagram, …). The selection pops back as a
 * [ListFilter]; the chat list's bottom-right menu opens this panel. It was
 * named "Accounts" until the Phase 14 feedback pass — the rows are bridged
 * networks, not accounts.
 *
 * The result is a non-null [ListFilter] — the SDK only delivers non-null
 * screen results, so "All" needs its own value rather than a bare `null`.
 */
class AccountsScreen(
    sealedActivity: SealedLightActivity,
    private val accounts: List<String>,
    private val selected: ListFilter,
) : SimpleLightScreen<ListFilter>(sealedActivity) {

    /** Leaving the app from here still resets the list to Favorites. */
    override fun onAppPause() {
        super.onAppPause()
        AppReopen.markLeft()
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back to chats",
                    ),
                    center = LightTopBarCenter.Text("Networks"),
                )
                LightScrollView {
                    AccountRow(
                        label = "Favorites",
                        active = selected == ListFilter.Favorites,
                        onClick = { goBack(ListFilter.Favorites) },
                    )
                    AccountRow(
                        label = "All",
                        active = selected == ListFilter.All,
                        onClick = { goBack(ListFilter.All) },
                    )
                    accounts.forEach { account ->
                        AccountRow(
                            label = account,
                            active = selected == ListFilter.Network(account),
                            onClick = { goBack(ListFilter.Network(account)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountRow(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    LightText(
        text = label,
        // Networks is an option panel — row label at Heading per DESIGN.md.
        variant = LightTextVariant.Heading,
        // Every row full color; the selected one is underlined — selection is
        // conveyed by underline, not color (design rule, feedback 2026-08-21).
        underline = active,
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            // Generous vertical padding — the choices need air between them
            // (feedback 2026-08-22: 1.5 gu was too roomy; the LP3's Ringer
            // Mode rows sit at a 200 px pitch, which is ~1.2 gu around the
            // Heading box).
            .padding(horizontal = 2f.gridUnitsAsDp(), vertical = 1.2f.gridUnitsAsDp()),
    )
}
