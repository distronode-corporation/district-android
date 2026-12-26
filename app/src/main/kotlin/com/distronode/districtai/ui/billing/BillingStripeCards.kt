// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.billing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.distronode.districtai.l10n.WireCategory
import com.distronode.districtai.l10n.appLanguage
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.ButtonSize
import com.distronode.districtai.core.designsystem.ButtonVariant
import com.distronode.districtai.core.designsystem.DistrictBadge
import com.distronode.districtai.core.designsystem.DistrictButton
import com.distronode.districtai.core.designsystem.DistrictCard
import com.distronode.districtai.core.designsystem.DistrictRowDivider
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.designsystem.Eyebrow
import com.distronode.districtai.core.designsystem.Tone
import com.distronode.districtai.core.model.BillingInvoice
import com.distronode.districtai.core.model.BillingSubscription
import com.distronode.districtai.core.model.SUBSCRIPTION_STATUS_ACTIVE
import com.distronode.districtai.core.model.SUBSCRIPTION_STATUS_PAST_DUE
import com.distronode.districtai.core.model.SUBSCRIPTION_STATUS_UNPAID
import com.distronode.districtai.core.model.StripeBilling
import com.distronode.districtai.l10n.wireLabel
import com.distronode.districtai.ui.analytics.formatUsageAmount

/**
 * The cards built from STRIPE's answer, plus the two states that answer stands in for.
 *
 * ⛔ EVERY MONEY VALUE THAT REACHES THIS FILE IS IN **CENTS** and goes through [formatCents]. There
 * is no other conversion anywhere in the screen; adding a second one is how the two surfaces start
 * quoting different numbers for the same invoice.
 *
 * ⛔ AND NOTHING HERE MUTATES ANYTHING. The only tappable element is an invoice row, which hands a
 * Stripe-hosted URL to the system browser. No upgrade, no cancel, no card editor — Google Play's
 * Payments policy, not a preference. See `BillingScreen`.
 */

/**
 * Every active subscription, its price, and the date it turns over.
 *
 * ⛔ "renews" VERSUS "ends" IS DECIDED BY `cancelAtPeriodEnd`, AND GETTING IT BACKWARDS TELLS A
 * CUSTOMER WHO HAS ALREADY CANCELLED THAT THEY ARE ABOUT TO BE BILLED AGAIN. Same date, opposite
 * meaning.
 *
 * ⚠️ An empty list is a legitimate answer — this account has no Stripe subscription — and it is NOT
 * the same as [StripeUnavailableCard], which is a separate state entirely. The two shapes differ on
 * the wire by one key; see `StripeBilling`.
 */
@Composable
internal fun SubscriptionsCard(detail: StripeBilling) {
    DistrictCard(
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(BILLING_SUBSCRIPTIONS_DESCRIPTION),
    ) {
        Eyebrow(stringResource(R.string.billing_subscriptions_title))
        if (detail.subscriptions.isEmpty()) {
            Text(
                text = stringResource(R.string.billing_subscriptions_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = DistrictTheme.colors.mutedForeground,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.tight)
                    .testTag(BILLING_SUBSCRIPTIONS_EMPTY_DESCRIPTION),
            )
            return@DistrictCard
        }
        detail.subscriptions.forEach { SubscriptionRow(it) }
    }
}

@Composable
private fun SubscriptionRow(subscription: BillingSubscription) {
    val language = appLanguage()
    Column(modifier = Modifier.padding(top = DistrictTheme.spacing.tight)) {
        // Top-aligned with a gap: centred against a plan name that wraps at a large font, the price
        // landed on its middle line and read as part of the name (visual QA AB6).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.tight),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = subscription.tierName,
                style = MaterialTheme.typography.bodyMedium,
                color = DistrictTheme.colors.foreground,
                modifier = Modifier.weight(1f),
            )
            // ⛔ CENTS. An absent amount renders NOTHING rather than "0.00", which would quote a
            // free plan to someone who is paying. ⛔ AND NO PERIOD: the price can be a year's, and the
            // answer does not say which.
            subscription.amount?.let {
                Text(
                    text = frenchMoney(it, subscription.currency, language)
                        ?: stringResource(R.string.billing_amount, formatCents(it, language)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = DistrictTheme.colors.foreground,
                )
            }
        }
        // ⚠️ ONLY WHEN IT IS NOT SIMPLY ACTIVE: the date below reads as good news on its own, also under a
        // subscription whose payment did not go through.
        subscription.status.takeIf { it.isNotBlank() && it != SUBSCRIPTION_STATUS_ACTIVE }?.let {
            DistrictBadge(
                text = wireLabel(WireCategory.BILLING_SUBSCRIPTION_STATUS, it),
                tone = subscriptionTone(it),
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.hairline)
                    .testTag(subscriptionStatusDescription(subscription.id)),
            )
        }
        subscription.currentPeriodEnd?.let { end ->
            Text(
                // ⛔ See the ⛔ on the card. The flag chooses the sentence, not the date.
                text = if (subscription.cancelAtPeriodEnd) {
                    stringResource(R.string.billing_ends_on, formatUnixSeconds(end, language = language))
                } else {
                    stringResource(R.string.billing_renews_on, formatUnixSeconds(end, language = language))
                },
                style = MaterialTheme.typography.bodySmall,
                color = DistrictTheme.colors.mutedForeground,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.hairline)
                    .testTag(renewalDescription(subscription.id)),
            )
        }
        // ⚠️ EXACTLY ONE OF percentOff/amountOff arrives, and the server sends neither key when
        // Stripe's field was null — so a coupon with neither still renders, by name.
        subscription.discount?.let { discount ->
            Text(
                text = discount.percentOff?.let {
                    stringResource(
                        R.string.billing_discount_percent,
                        discount.couponName,
                        formatUsageAmount(it, appLanguage()),
                    )
                } ?: discount.amountOff?.let {
                    // ⚠️ The subscription's currency: Stripe applies an amount-off coupon only in it.
                    frenchMoney(it, subscription.currency, language)
                        ?.let { money -> stringResource(R.string.billing_money_discount, discount.couponName, money) }
                        ?: stringResource(
                            R.string.billing_discount_amount,
                            discount.couponName,
                            formatCents(it, language),
                        )
                } ?: discount.couponName,
                style = MaterialTheme.typography.bodySmall,
                color = DistrictTheme.colors.success,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.hairline)
                    .testTag(BILLING_DISCOUNT_DESCRIPTION),
            )
        }
    }
}

/**
 * The invoice history.
 *
 * ⛔ A ROW OPENS STRIPE'S OWN HOSTED INVOICE IN THE BROWSER, AND ONLY WHEN THERE IS A URL TO OPEN.
 * `hosted_invoice_url` is null until an invoice is finalised, which is the most ordinary row there
 * is — this month's, before it is paid — so a row without one is rendered without an action rather
 * than with a dead one.
 *
 * ⚠️ THE SYSTEM BROWSER, NOT A WEBVIEW, AND THE SAME LAUNCHER SIGN-IN AND ACCOUNT DELETION USE. The
 * hosted invoice is a Stripe-authenticated page; a WebView could neither carry the user's session
 * nor be trusted to. Wired in `DistrictNavHost`.
 *
 * ⚠️ `invoicesHasMore` IS SURFACED. The server caps the list at 10, so a client that stayed silent
 * would present a truncated history as a complete one — the same truthfulness signal the Inbox's
 * `scanned`/`scanLimit` pair carries.
 */
@Composable
internal fun InvoicesCard(detail: StripeBilling, onOpenInvoice: (String) -> Unit) {
    DistrictCard(
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(BILLING_INVOICES_DESCRIPTION),
    ) {
        Eyebrow(stringResource(R.string.billing_invoices_title))
        if (detail.invoices.isEmpty()) {
            Text(
                text = stringResource(R.string.billing_invoices_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = DistrictTheme.colors.mutedForeground,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.tight)
                    .testTag(BILLING_INVOICES_EMPTY_DESCRIPTION),
            )
            return@DistrictCard
        }
        detail.invoices.forEach { invoice ->
            InvoiceRow(invoice, onOpenInvoice)
            DistrictRowDivider()
        }
        if (detail.invoicesHasMore) {
            Text(
                text = stringResource(R.string.billing_invoices_truncated),
                style = MaterialTheme.typography.bodySmall,
                color = DistrictTheme.colors.mutedForeground,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.tight)
                    .testTag(BILLING_INVOICES_TRUNCATED_DESCRIPTION),
            )
        }
    }
}

@Composable
private fun InvoiceRow(invoice: BillingInvoice, onOpenInvoice: (String) -> Unit) {
    val language = appLanguage()
    val url = invoice.hostedInvoiceUrl?.takeIf { it.isNotBlank() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // ⚠️ Clickable ONLY when there is somewhere to go. A row that looks tappable and does
            // nothing is worse than a plain one, and an unfinalised invoice has no page yet.
            .then(if (url == null) Modifier else Modifier.clickable { onOpenInvoice(url) })
            .padding(vertical = DistrictTheme.spacing.tight)
            .testTag(invoiceDescription(invoice.id)),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                // ⚠️ UNIX SECONDS. The multiplication lives in `formatUnixSeconds` and nowhere else.
                text = formatUnixSeconds(invoice.created, language = language),
                style = MaterialTheme.typography.bodyMedium,
                color = DistrictTheme.colors.mutedForeground,
                modifier = Modifier.weight(1f),
            )
            Text(
                // ⛔ CENTS, and an OPEN invoice shows what is OWED rather than the zero it has been
                // paid. See [invoiceAmountCents].
                text = frenchMoney(invoiceAmountCents(invoice), invoice.currency, language)
                    ?: stringResource(R.string.billing_amount, formatCents(invoiceAmountCents(invoice), language)),
                style = MaterialTheme.typography.bodyMedium,
                color = DistrictTheme.colors.foreground,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = DistrictTheme.spacing.hairline),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            invoice.status?.takeIf { it.isNotBlank() }?.let {
                DistrictBadge(text = wireLabel(WireCategory.BILLING_INVOICE_STATUS, it), tone = invoiceTone(it))
            }
            // ⛔ THE TAX LINE TAKES THE ROW'S SPARE WIDTH AND WRAPS IN IT; the button keeps its own.
            // An unweighted tax text plus an empty weighted spacer left "Ouvrir" no width at all at
            // 200% font, so the only way to open the invoice was off screen (visual QA AB5).
            Box(modifier = Modifier.weight(1f).padding(horizontal = DistrictTheme.spacing.tight)) {
                // ⚠️ Tax is SUMMED server-side, so a zero here is measured rather than absent. Shown
                // only when non-zero: an "incl. $0.00 tax" line is noise on every untaxed invoice.
                if (invoice.tax > 0) {
                    Text(
                        text = frenchMoney(invoice.tax, invoice.currency, language)
                            ?.let { money -> stringResource(R.string.billing_money_tax, money) }
                            ?: stringResource(R.string.billing_invoice_tax, formatCents(invoice.tax, language)),
                        style = MaterialTheme.typography.bodySmall,
                        color = DistrictTheme.colors.mutedForeground,
                    )
                }
            }
            if (url != null) {
                DistrictButton(
                    text = stringResource(R.string.billing_invoice_open),
                    onClick = { onOpenInvoice(url) },
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Sm,
                    modifier = Modifier.testTag(invoiceOpenDescription(invoice.id)),
                )
            }
        }
    }
}

/** ⚠️ As [invoiceTone]: a word this build does not know stays neutral. */
private fun subscriptionTone(status: String): Tone = when (status) {
    SUBSCRIPTION_STATUS_PAST_DUE, SUBSCRIPTION_STATUS_UNPAID -> Tone.Warning
    else -> Tone.Neutral
}

/** ⚠️ Stripe's own words. Anything unrecognised stays neutral rather than being guessed at. */
private fun invoiceTone(status: String): Tone = when (status) {
    INVOICE_STATUS_PAID -> Tone.Success
    INVOICE_STATUS_OPEN, INVOICE_STATUS_UNCOLLECTIBLE -> Tone.Warning
    else -> Tone.Neutral
}

/**
 * ⛔ THE CARD THAT MUST NEVER BE AN EMPTY INVOICE LIST. `billingUnavailable: true` means we could
 * not reach Stripe — the subscription and the invoices still exist, we simply could not read them.
 * Drawing an empty list instead would tell a paying customer they have no plan: the "we could not
 * look" / "there is nothing" conflation, which on the web can route a paying customer to a checkout
 * page.
 *
 * ⚠️ NO RETRY BUTTON HERE SPECIFICALLY. The plan card beside this one is correct and current, and
 * the screen-level reload is still available; a retry attached to a vendor outage invites a
 * customer to tap repeatedly at something they cannot fix.
 */
@Composable
internal fun StripeUnavailableCard() {
    DistrictCard(
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(BILLING_UNAVAILABLE_DESCRIPTION),
    ) {
        Eyebrow(stringResource(R.string.billing_unavailable_title))
        Text(
            text = stringResource(R.string.billing_unavailable_body),
            style = MaterialTheme.typography.bodyMedium,
            color = DistrictTheme.colors.mutedForeground,
            modifier = Modifier.padding(top = DistrictTheme.spacing.tight),
        )
    }
}

/** Whose bill this is, when it is not the bill of the workspace on screen. */
@Composable
internal fun OtherWorkspaceNote() {
    Text(
        text = stringResource(R.string.billing_other_workspace),
        style = MaterialTheme.typography.bodyMedium,
        color = DistrictTheme.colors.mutedForeground,
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(BILLING_OTHER_WORKSPACE_DESCRIPTION),
    )
}

/**
 * The monthly ceiling on overage spending, and whether it has already stopped calls.
 *
 * ⛔ THE SECOND WAY A WORKSPACE LOSES ITS PHONE LINE, and not the overage card's: see
 * [StripeBilling.overageSpendCapExceeded]. No other screen of this app would say so.
 *
 * ⛔ AN UNREAD CAP IS NOT "NO CAP". The service answers `overagePolicy` from the same row and leaves it
 * null when it could not read it, and one that does not know the cap leaves `overageSpendCapExceeded` out.
 */
@Composable
internal fun SpendCapCard(detail: StripeBilling) {
    val exceeded = detail.overageSpendCapExceeded == true
    val known = detail.overagePolicy != null && detail.overageSpendCapExceeded != null
    // ⛔ NULL AND 0 ARE DIFFERENT: 0 is a ceiling of nothing. ⚠️ Our own setting, in cents, with no
    // currency on it.
    val ceiling = detail.overageSpendCapCents?.let {
        val amount = stringResource(R.string.billing_amount, formatCents(it.toLong(), appLanguage()))
        stringResource(R.string.billing_spend_cap_set, amount)
    } ?: if (known) stringResource(R.string.billing_spend_cap_none) else null
    if (ceiling == null && !exceeded) return
    DistrictCard(
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(BILLING_SPEND_CAP_DESCRIPTION),
    ) {
        Eyebrow(stringResource(R.string.billing_spend_cap_title))
        if (ceiling != null) SpendCapLine(ceiling)
        if (exceeded) {
            DistrictBadge(
                text = stringResource(R.string.billing_spend_cap_blocked),
                tone = Tone.Danger,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.tight)
                    .testTag(BILLING_SPEND_CAP_BLOCKED_DESCRIPTION),
            )
            SpendCapLine(stringResource(R.string.billing_spend_cap_remedy))
        }
    }
}

@Composable
private fun SpendCapLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = DistrictTheme.colors.mutedForeground,
        modifier = Modifier.padding(top = DistrictTheme.spacing.tight),
    )
}
