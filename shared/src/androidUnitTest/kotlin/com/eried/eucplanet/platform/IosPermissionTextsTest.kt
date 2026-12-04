package com.eried.eucplanet.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The iPhone's permission prompts come from Info.plist in English and from
 * iosApp/<locale>.lproj/InfoPlist.strings in every other language the app
 * declares. A prompt added to Info.plist, or a language added to
 * CFBundleLocalizations, must arrive translated everywhere.
 */
class IosPermissionTextsTest {

    /** Walks up from the test working dir until [relative] exists. */
    private fun repoFile(relative: String): File {
        var dir: File? = File(java.lang.System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            File(dir, relative).takeIf { it.exists() }?.let { return it }
            dir = dir.parentFile
        }
        error("Could not locate '$relative' from ${java.lang.System.getProperty("user.dir")}")
    }

    private val plist = repoFile("iosApp/Info.plist").readText()

    /** Info.plist's usage descriptions and the app's own EUC* texts (the Listen action's name), key to English text. */
    private val english: Map<String, String> =
        Regex("<key>(NS\\w+UsageDescription|EUC\\w+)</key>\\s*<string>([^<]*)</string>")
            .findAll(plist).associate { it.groupValues[1] to it.groupValues[2] }

    private val locales: List<String> =
        Regex("<key>CFBundleLocalizations</key>\\s*<array>(.*?)</array>", RegexOption.DOT_MATCHES_ALL)
            .find(plist)!!.groupValues[1]
            .let { Regex("<string>([^<]*)</string>").findAll(it).map { m -> m.groupValues[1] }.toList() }

    private fun strings(locale: String): Map<String, String> =
        Regex("\"(\\w+)\"\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\";")
            .findAll(repoFile("iosApp/$locale.lproj/InfoPlist.strings").readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun everyLanguageHasEveryPrompt() {
        assertTrue("no usage descriptions found in Info.plist", english.isNotEmpty())
        for (locale in locales) {
            val texts = strings(locale)
            assertEquals("iosApp/$locale.lproj/InfoPlist.strings", english.keys, texts.keys)
            texts.forEach { (key, text) -> assertTrue("$locale $key is empty", text.isNotBlank()) }
        }
    }

    @Test
    fun englishMatchesInfoPlist() {
        assertEquals(english, strings("en"))
    }

    /** The Listen action's name is the dashboard's Listen tile, word for word, in every language. */
    @Test
    fun listenActionNameIsTheListenTile() {
        val androidFolder = mapOf(
            "en" to "values", "en-GB" to "values-en-rGB", "es-419" to "values-b+es+419", "id" to "values-in",
            "nb" to "values-no", "pt-BR" to "values-pt-rBR", "pt-PT" to "values-pt-rPT",
            "zh-Hans" to "values-zh", "zh-Hant" to "values-zh-rTW",
        )
        for (locale in locales + "en") {
            val res = repoFile("app/src/main/res/${androidFolder[locale] ?: "values-$locale"}/strings.xml").readText()
            val tile = Regex("<string name=\"action_chip_voice_listen\">([^<]*)</string>").find(res)!!.groupValues[1]
            assertEquals("$locale EUCIntentListen", tile, strings(locale)["EUCIntentListen"])
        }
    }

    /** The share extension's two lines (iosApp/ShareExtension), in every language the app has, none left empty. */
    @Test
    fun shareExtensionSpeaksEveryLanguage() {
        val keys = setOf("ShareSentTitle", "ShareSentBody")
        for (locale in locales + "en") {
            val texts = Regex("\"(\\w+)\"\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\";")
                .findAll(repoFile("iosApp/ShareExtension/$locale.lproj/Localizable.strings").readText())
                .associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals("iosApp/ShareExtension/$locale.lproj/Localizable.strings", keys, texts.keys)
            texts.forEach { (key, text) -> assertTrue("$locale $key is empty", text.isNotBlank()) }
        }
    }
}
