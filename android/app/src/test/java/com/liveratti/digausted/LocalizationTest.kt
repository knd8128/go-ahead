package com.liveratti.digausted

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every word the user reads comes from string resources: English by default, Mexican Spanish in
 * `values-es`. The app's name is «Go Ahead» in every language; «Diga usted» is only the Spanish
 * main-screen heading.
 */
class LocalizationTest {
    private val res = File("src/main/res")

    private fun strings(dir: String): Map<String, Pair<String, Boolean>> {
        val xml = File(res, "$dir/strings.xml").readText()
        return Regex("""<string name="([a-z_]+)"( translatable="false")?>(.*?)</string>""")
            .findAll(xml).associate { it.groupValues[1] to (it.groupValues[3] to it.groupValues[2].isNotEmpty()) }
    }

    @Test
    fun `every translatable English string has a Spanish one, and nothing else`() {
        val en = strings("values")
        val es = strings("values-es")
        val translatable = en.filterValues { !it.second }.keys
        assertEquals(translatable.sorted(), es.keys.sorted())
        es.forEach { (key, value) ->
            val placeholders = { s: String -> Regex("""%\d\$[sd]""").findAll(s).map { it.value }.sorted().toList() }
            assertEquals("placeholders of $key", placeholders(en.getValue(key).first), placeholders(value.first))
        }
    }

    @Test
    fun `the app is Go Ahead everywhere, and Diga usted is the Spanish heading`() {
        assertEquals("Go Ahead" to true, strings("values")["app_name"])
        assertEquals("Diga usted", strings("values-es")["main_title"]?.first)
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("android:label=\"@string/app_name\""))
    }

    @Test
    fun `no Spanish words are hardcoded in the code the user sees`() {
        val spanish = Regex("""[áéíóúñ¿¡«»]""")
        File("src/main/java").walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            file.readLines().forEachIndexed { i, line ->
                val code = line.substringBefore("//").trim()
                if (code.startsWith("*") || code.startsWith("/*")) return@forEachIndexed
                val literals = Regex("\"[^\"]*\"").findAll(code).map { it.value }
                literals.forEach { assertTrue("${file.name}:${i + 1} $it", !spanish.containsMatchIn(it)) }
            }
        }
    }
}
