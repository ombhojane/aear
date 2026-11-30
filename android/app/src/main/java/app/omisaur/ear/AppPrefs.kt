package app.omisaur.ear

import android.content.Context
import org.json.JSONObject

/**
 * "Preferred apps": per category, the app Omi uses when the user doesn't name one.
 * Only installed apps are offered. Sent to the brain with every turn (explicit > learned habits;
 * the user's words in the moment still win).
 */
object AppPrefs {
    data class Option(val label: String, val pkg: String)
    data class Category(val key: String, val title: String, val hint: String, val options: List<Option>)

    private const val SMS = "sms"   // pseudo-package: the phone's own SMS

    val CATEGORIES = listOf(
        Category("messaging", "Messaging", "“Text Sahil I'm late”", listOf(
            Option("WhatsApp", "com.whatsapp"), Option("WhatsApp Business", "com.whatsapp.w4b"), Option("SMS", SMS),
            Option("Telegram", "org.telegram.messenger"), Option("Signal", "org.thoughtcrime.securesms"))),
        Category("music", "Music", "“Play Arijit Singh”", listOf(
            Option("Spotify", "com.spotify.music"), Option("YouTube Music", "com.google.android.apps.youtube.music"),
            Option("YouTube Music", "app.revanced.android.apps.youtube.music"), Option("YouTube", "com.google.android.youtube"),
            Option("JioSaavn", "com.jio.media.jiobeats"), Option("Wynk", "tv.accedo.airtel.wynk"), Option("Apple Music", "com.apple.android.music"),
            Option("Gaana", "com.gaana"), Option("Amazon Music", "com.amazon.mp3"))),
        Category("video", "Video", "“Play the Ramayan trailer”", listOf(
            Option("YouTube", "com.google.android.youtube"), Option("Netflix", "com.netflix.mediaclient"),
            Option("Prime Video", "com.amazon.avod.thirdpartyclient"), Option("JioHotstar", "in.startv.hotstar"))),
        Category("food", "Food", "“Order paneer tikka”", listOf(
            Option("Swiggy", "in.swiggy.android"), Option("Zomato", "com.application.zomato"))),
        Category("groceries", "Groceries", "“Get milk and bread”", listOf(
            Option("Zepto", "com.zeptoconsumerapp"), Option("Blinkit", "com.grofers.customerapp"),
            Option("Swiggy Instamart", "in.swiggy.android"), Option("BigBasket", "com.bigbasket.mobileapp"))),
        Category("rides", "Rides", "“Book a cab to the airport”", listOf(
            Option("Uber", "com.ubercab"), Option("Ola", "com.olacabs.customer"), Option("Rapido", "com.rapido.passenger"),
            Option("Namma Yatri", "in.juspay.nammayatri"))),
        Category("shopping", "Shopping", "“Search running shoes”", listOf(
            Option("Amazon", "in.amazon.mShop.android.shopping"), Option("Flipkart", "com.flipkart.android"),
            Option("Myntra", "com.myntra.android"), Option("Meesho", "com.meesho.supply"))),
    )

    private fun sp(c: Context) = c.getSharedPreferences("omi_app_prefs", Context.MODE_PRIVATE)

    private fun installed(c: Context, pkg: String) = pkg == SMS ||
        runCatching { c.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /** Installed options for a category (deduplicated by label). */
    fun options(c: Context, cat: Category): List<Option> = cat.options.filter { installed(c, it.pkg) }.distinctBy { it.label }

    /** The chosen option, or the first installed one when the user hasn't picked. */
    fun chosen(c: Context, cat: Category): Option? {
        val opts = options(c, cat)
        val saved = sp(c).getString(cat.key, null)
        return opts.firstOrNull { it.pkg == saved } ?: opts.firstOrNull()
    }

    fun isExplicit(c: Context, cat: Category) = sp(c).contains(cat.key)

    fun set(c: Context, cat: Category, opt: Option) = sp(c).edit().putString(cat.key, opt.pkg).apply()

    fun musicPackage(c: Context): String? = CATEGORIES.first { it.key == "music" }.let { if (isExplicit(c, it)) chosen(c, it)?.pkg else null }

    /** {"messaging":"WhatsApp", "music":"Spotify", …} — only categories the user explicitly set. */
    fun asJson(c: Context): JSONObject {
        val o = JSONObject()
        for (cat in CATEGORIES) if (isExplicit(c, cat)) chosen(c, cat)?.let { o.put(cat.key, it.label) }
        return o
    }
}
