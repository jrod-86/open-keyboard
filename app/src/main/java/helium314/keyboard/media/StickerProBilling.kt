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
 * Manages the one-time Google Play Billing unlock (`open_keyboard_pro_stickers`) that grants access
 * to all `"tier": "pro"` sticker packs in the Open Keyboard Sticker Store (current and future).
 */
class StickerProBilling(
    context: Context,
    private val onStatusMessage: (String) -> Unit = {},
) : PurchasesUpdatedListener {

    companion object {
        const val PRODUCT_ID = "open_keyboard_pro_stickers"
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

    private val _formattedPrice = MutableStateFlow<String?>(null)
    val formattedPrice: StateFlow<String?> = _formattedPrice.asStateFlow()

    private var productDetails: ProductDetails? = null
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
                    queryProduct()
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

    private fun queryProduct() {
        val client = billingClient ?: return
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { result, list ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                productDetails = list.firstOrNull()
                _formattedPrice.value = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
            }
        }
    }

    fun restorePurchases(silent: Boolean = false) {
        val client = billingClient
        if (client == null || !client.isReady) {
            if (!silent) onStatusMessage("Google Play Billing isn't available on this device.")
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (!silent) onStatusMessage("Couldn't check purchases right now.")
                return@queryPurchasesAsync
            }
            val active = purchases.any {
                it.products.contains(PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (active) {
                purchases.filter { it.products.contains(PRODUCT_ID) }.forEach { acknowledgeIfNeeded(it) }
                setPlayUnlocked(true)
                if (!silent) onStatusMessage("Open Keyboard Pro restored!")
            } else {
                setPlayUnlocked(false)
                if (!silent) onStatusMessage("No Pro purchase found on this Google account.")
            }
        }
    }

    fun launchPurchase(activity: Activity) {
        val client = billingClient
        val details = productDetails
        if (client == null || !client.isReady || details == null) {
            onStatusMessage(
                "Google Play purchase isn't configured yet (product ID: $PRODUCT_ID). " +
                    if (BuildConfig.DEBUG) "Use 'Test Unlock (Debug)' to preview Pro packs." else "Install from Google Play to unlock Pro."
            )
            return
        }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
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
                    .filter { it.products.contains(PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                    .forEach { purchase ->
                        acknowledgeIfNeeded(purchase)
                        setPlayUnlocked(true)
                        onStatusMessage("Open Keyboard Pro unlocked! You can now download all Pro packs.")
                    }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                setPlayUnlocked(true)
                onStatusMessage("You already own Open Keyboard Pro!")
            }
            else -> onStatusMessage("Purchase didn't complete: ${result.debugMessage}")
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
