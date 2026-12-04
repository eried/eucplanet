package com.eried.eucplanet.platform

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.StringResource

@Composable
actual fun stringResource(res: StringResource): String =
    org.jetbrains.compose.resources.stringResource(res)

@Composable
actual fun stringResource(res: StringResource, vararg formatArgs: Any): String =
    org.jetbrains.compose.resources.stringResource(res).format(*formatArgs)

// In [languageTag] (the voice's language, which can differ from the app's),
// as Android reads it through a context in that locale. Blank is the app's language.
@Composable
actual fun stringResourceInLanguage(res: StringResource, languageTag: String): String =
    androidx.compose.runtime.remember(res, languageTag) {
        com.eried.eucplanet.app.IosLanguageStrings.forTag(languageTag).text(res)
    }

@Composable
actual fun rememberStringReader(): (StringResource) -> String =
    androidx.compose.runtime.remember {
        { res -> kotlinx.coroutines.runBlocking { org.jetbrains.compose.resources.getString(res) } }
    }

@Composable
actual fun rememberStringFormatter(): (StringResource, List<Any>) -> String =
    androidx.compose.runtime.remember {
        { res, args ->
            val raw = kotlinx.coroutines.runBlocking { org.jetbrains.compose.resources.getString(res) }
            if (args.isEmpty()) raw else raw.format(*args.toTypedArray())
        }
    }

@Composable
actual fun pluralStringResource(
    res: org.jetbrains.compose.resources.PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String {
    val raw = org.jetbrains.compose.resources.pluralStringResource(res, quantity)
    return if (formatArgs.isEmpty()) raw else raw.format(*formatArgs)
}

@Composable
actual fun stringArrayResource(res: org.jetbrains.compose.resources.StringArrayResource): List<String> =
    org.jetbrains.compose.resources.stringArrayResource(res)
