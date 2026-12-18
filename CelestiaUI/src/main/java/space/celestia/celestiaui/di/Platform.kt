package space.celestia.celestiaui.di

data class Platform(
    val name: String,
    val flavor: String?,
    private val countryCode: suspend () -> String? = { null }
) {
    suspend fun distribution(): String? {
        if (flavor != "play") return flavor
        val region = countryCode() ?: return flavor
        return if (region.length == 2 && region.all { it in 'A'..'Z' }) "$flavor.$region" else flavor
    }
}