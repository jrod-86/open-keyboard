// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages the Google Play Billing subscription (`open_hub_pro`) with two base plans:
 * - `yearly` ($14.99/yr with 28-day free trial)
 * - `monthly` ($2.99/mo)
 * Unlocks all `"tier": "pro"` packs in the Sticker Store.
 */
class StickerProBilling(
    context: Context,
    private val onStatusMessage: (String) -> Unit = {},
) : PurchasesUpdatedListener {

    companion object {
        const val SUB_PRODUCT_ID = "open_hub_pro"
        const val BASE_PLAN_YEARLY = "yearly"
        const val BASE_PLAN_MONTHLY = "monthly"
        private const val PREFS = "sticker_pro_billing"
        private const val KEY_UNLOCKED = "pro_unlocked"
        private const val KEY_DEBUG_UNLOCKED = "debug_pro_unlocked"
        private const val TAG = "StickerProBilling"

        fun isUnlockedCached(ctx: Context): Boolean {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return prefs.getBoolean(KEY_UNLOCKED, false) ||
                (BuildConfig.DEBUG && prefs.getBoolean(KEY_DEBUG_UNLOCKED, false))
        }
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _isProUnlocked = MutableStateFlow(isUnlockedCached(appContext))
    val isProUnlocked: StateFlow<Boolean> = _isProUnlocked.asStateFlow()

    private val _yearlyPrice = MutableStateFlow<String?>(null)
    val yearlyPrice: StateFlow<String?> = _yearlyPrice.asStateFlow()

    private val _monthlyPrice = MutableStateFlow<String?>(null)
    val monthlyPrice: StateFlow<String?> = _monthlyPrice.asStateFlow()

    private var productDetails: ProductDetails? = null
    private var yearlyOfferToken: String? = null
    private var monthlyOfferToken: String? = null
    private var billingClient: BillingClient? = null

    fun start() {
        val client = BillingClient.newBuilder(appContext)
            .setListener(this)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
            )
            .build()
        billingClient = client
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    querySubscription()
                    restorePurchases(silent = true)
                } else {
                    Log.w(TAG, "Billing setup unavailable: ${result.debugMessage}")
                }
            }

            override fun onBillingServiceDisconnected() {
                Log.w(TAG, "Billing service disconnected")
            }
        })
    }

    fun end() {
        runCatching { billingClient?.endConnection() }
        billingClient = null
    }

    private fun querySubscription() {
        val client = billingClient ?: return
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(SUB_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { result, list ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryProductDetailsAsync
            val details = list.firstOrNull() ?: return@queryProductDetailsAsync
            productDetails = details
            val offers = details.subscriptionOfferDetails.orEmpty()

            // Prefer free-trial offer (offerId != null) for yearly plan if eligible, else base plan
            val yearlyOffers = offers.filter { it.basePlanId == BASE_PLAN_YEARLY }
            val chosenYearly = yearlyOffers.firstOrNull { !it.offerId.isNullOrBlank() } ?: yearlyOffers.firstOrNull()
            yearlyOfferToken = chosenYearly?.offerToken
            _yearlyPrice.value = chosenYearly?.pricingPhases?.pricingPhaseList
                ?.lastOrNull { it.priceAmountMicros > 0 }?.formattedPrice

            val chosenMonthly = offers.firstOrNull { it.basePlanId == BASE_PLAN_MONTHLY && it.offerId.isNullOrBlank() }
                ?: offers.firstOrNull { it.basePlanId == BASE_PLAN_MONTHLY }
            monthlyOfferToken = chosenMonthly?.offerToken
            _monthlyPrice.value = chosenMonthly?.pricingPhases?.pricingPhaseList
                ?.lastOrNull { it.priceAmountMicros > 0 }?.formattedPrice
        }
    }

    fun restorePurchases(silent: Boolean = false) {
        val client = billingClient
        if (client == null || !client.isReady) {
            if (!silent) onStatusMessage("Google Play Billing isn't available on this device.")
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (!silent) onStatusMessage("Couldn't check subscriptions right now.")
                return@queryPurchasesAsync
            }
            val active = purchases.any {
                it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (active) {
                purchases.filter { it.products.contains(SUB_PRODUCT_ID) }.forEach { acknowledgeIfNeeded(it) }
                setPlayUnlocked(true)
                if (!silent) onStatusMessage("Open Hub Pro subscription restored!")
            } else {
                setPlayUnlocked(false)
                if (!silent) onStatusMessage("No active Open Hub Pro subscription found on this Google account.")
            }
        }
    }

    fun launchSubscription(activity: Activity, yearly: Boolean) {
        val client = billingClient
        val details = productDetails
        val offerToken = if (yearly) yearlyOfferToken else monthlyOfferToken
        if (client == null || !client.isReady || details == null || offerToken == null) {
            onStatusMessage(
                "Google Play subscription isn't configured yet (ID: $SUB_PRODUCT_ID / ${if (yearly) BASE_PLAN_YEARLY else BASE_PLAN_MONTHLY}). " +
                    if (BuildConfig.DEBUG) "Use 'Test Unlock' to preview Pro packs." else "Install from Google Play to start your trial."
            )
            return
        }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        client.launchBillingFlow(activity, flowParams)
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty()
                    .filter { it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                    .forEach { purchase ->
                        acknowledgeIfNeeded(purchase)
                        setPlayUnlocked(true)
                        onStatusMessage("Open Hub Pro unlocked! Enjoy all Pro packs.")
                    }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                setPlayUnlocked(true)
                onStatusMessage("You already have Open Hub Pro!")
            }
            else -> onStatusMessage("Subscription didn't complete: ${result.debugMessage}")
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient?.acknowledgePurchase(params) { res ->
            if (res.responseCode != BillingClient.BillingResponseCode.OK) {
                Log.w(TAG, "Acknowledge failed: ${res.debugMessage}")
            }
        }
    }

    private fun setPlayUnlocked(unlocked: Boolean) {
        prefs.edit().putBoolean(KEY_UNLOCKED, unlocked).apply()
        _isProUnlocked.value = isUnlockedCached(appContext)
    }

    fun setDebugProUnlocked(unlocked: Boolean) {
        if (!BuildConfig.DEBUG) return
        prefs.edit().putBoolean(KEY_DEBUG_UNLOCKED, unlocked).apply()
        _isProUnlocked.value = isUnlockedCached(appContext)
    }
}
