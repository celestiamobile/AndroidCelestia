package space.celestia.celestiaui.purchase

import androidx.compose.runtime.Composable

enum class PurchaseType(val rawValue: String) {
    Subscription("subscription"),
    Lifetime("lifetime"),
}

interface PurchaseManager {
    fun canUseInAppPurchase(): Boolean
    fun purchaseToken(): String?
    fun purchaseType(): PurchaseType?
    suspend fun countryCode(): String? = null
    @Composable
    fun ManagerScreen(preferredPlayOfferId: String?)
}