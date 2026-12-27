package com.aistra.hail.ui.about

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HUI
import com.aistra.hail.ui.PrivateDialogBuilder
import com.google.android.material.imageview.ShapeableImageView
import java.text.SimpleDateFormat

class AboutFragment : MainFragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    val installed = remember { HPackages.getUnhiddenPackageInfoOrNull(app.packageName)?.firstInstallTime }
                    AboutScreen(installed)
                }
            }
        }

    @Preview(showBackground = true)
    @Composable
    fun PreviewAboutScreen() = AppTheme { AboutScreen(System.currentTimeMillis()) }

    @Composable
    private fun AboutScreen(installTime: Long?) {
        var openLicenseDialog by remember { mutableStateOf(false) }
        if (openLicenseDialog) LicenseDialog { openLicenseDialog = false }
        Column(
            modifier = Modifier.verticalScroll(state = rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            Card(
                onClick = { openPage(HailData.URL_WHY_FREE_SOFTWARE) },
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = dimensionResource(R.dimen.padding_medium))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(
                        dimensionResource(R.dimen.padding_extra_small), Alignment.CenterVertically
                    ), horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(60.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                        contentScale = ContentScale.None
                    )
                    Text(
                        text = stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = stringResource(R.string.app_slogan), style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            OutlinedCard(modifier = Modifier.padding(horizontal = dimensionResource(R.dimen.padding_medium))) {
                ClickableItem(
                    icon = Icons.Outlined.Update, title = R.string.label_version, desc = HailData.VERSION
                ) { openPage(HailData.URL_RELEASES) }
                if (installTime != null) ClickableItem(
                    icon = Icons.Outlined.InstallMobile,
                    title = R.string.label_time,
                    desc = SimpleDateFormat.getDateInstance().format(installTime)
                ) {
                    if (!HUI.startActivity(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        HPackages.packageUri(app.packageName))) HUI.showToast(R.string.app_info_unavailable)
                }
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            OutlinedCard(modifier = Modifier.padding(horizontal = dimensionResource(R.dimen.padding_medium))) {
                ClickableItem(
                    icon = Icons.AutoMirrored.Filled.Send, title = R.string.action_telegram
                ) { openPage(HailData.URL_TELEGRAM) }
                ClickableItem(
                    icon = Icons.Outlined.Group, title = R.string.action_qq
                ) { openPage(HailData.URL_QQ) }
                ClickableItem(
                    icon = Icons.Outlined.LocalMall, title = R.string.action_fdroid,
                    desc = stringResource(R.string.about_upstream)
                ) { openPage(HailData.URL_FDROID) }
                ClickableItem(
                    icon = Icons.Outlined.Coffee, title = R.string.action_donate, onClick = ::openDonateDialog
                )
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            OutlinedCard(modifier = Modifier.padding(horizontal = dimensionResource(R.dimen.padding_medium))) {
                ClickableItem(
                    icon = Icons.Outlined.Code, title = R.string.action_github
                ) { openPage(HailData.URL_GITHUB) }
                ClickableItem(
                    icon = Icons.Outlined.Translate, title = R.string.action_translate
                ) { openPage(HailData.URL_TRANSLATE) }
                ClickableItem(
                    icon = Icons.Outlined.Description, title = R.string.action_licenses
                ) { openLicenseDialog = true }
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
        }
    }

    @Composable
    private fun ClickableItem(
        icon: ImageVector, @StringRes title: Int, desc: String? = null, onClick: () -> Unit
    ) = Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon, contentDescription = null, modifier = Modifier.padding(
                horizontal = dimensionResource(R.dimen.padding_medium),
                vertical = dimensionResource(if (desc == null) R.dimen.padding_medium else R.dimen.padding_large)
            )
        )
        Column {
            Text(text = stringResource(title), style = MaterialTheme.typography.bodyLarge)
            if (desc != null) Text(text = desc, style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun LicenseDialog(onDismiss: () -> Unit) = AlertDialog(
        title = { Text(text = stringResource(R.string.action_licenses)) },
        text = {
            SelectionContainer {
                Text(
                    text = buildAnnotatedString {
                        val lines = resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readLines() }
                        lines.forEach {
                            if (it.isNotBlank()) withLink(
                                LinkAnnotation.Url(
                                    it.substringAfter(": "),
                                    TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
                                )
                            ) {
                                append(it.substringBefore(": "))
                            }
                            if (it != lines.last()) append("\n\n")
                        }
                    }, modifier = Modifier.verticalScroll(state = rememberScrollState())
                )
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(text = stringResource(android.R.string.ok)) } })

    private fun openPage(url: String) {
        if (!HUI.openLink(url)) HUI.showToast(R.string.activity_not_found)
    }

    private fun openDonateDialog() {
        PrivateDialogBuilder(activity).setTitle(R.string.title_donate)
            .setSingleChoiceItems(R.array.donate_payment_entries, 0) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> if (HUI.openLink(HailData.URL_ALIPAY_API).not()) {
                        HUI.openLink(HailData.URL_ALIPAY)
                    }

                    1 -> PrivateDialogBuilder(activity).setTitle(R.string.title_donate)
                        .setView(ShapeableImageView(activity).apply {
                            val padding = resources.getDimensionPixelOffset(R.dimen.padding_large)
                            setPadding(0, padding, 0, padding)
                            setImageResource(R.mipmap.qr_wechat)
                        }).setPositiveButton(R.string.donate_wechat_scan) { _, _ ->
                            app.packageManager.getLaunchIntentForPackage("com.tencent.mm")?.let {
                                it.putExtra("LauncherUI.From.Scaner.Shortcut", true)
                                startActivity(it)
                            } ?: HUI.showToast(R.string.app_not_installed)
                        }.setNegativeButton(android.R.string.cancel, null).show()

                    2 -> HUI.openLink(HailData.URL_KOFI)
                    3 -> HUI.openLink(HailData.URL_LIBERAPAY)
                    4 -> HUI.openLink(HailData.URL_PAYPAL)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
}