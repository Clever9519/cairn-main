package com.cairnlabs.core.protection

import com.cairnlabs.core.VAULT_APP_NAME
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * P15.4: the Android resources agree with the code, and the source manifest has the disguise's shape
 * (the merged release manifest has the same checks in `androidApp/build.gradle.kts`, wired into `check`).
 *
 *  - the icons' path data equals [DisguiseArt]'s, which Settings draws for its preview;
 *  - each disguise has an adaptive icon with a themed (monochrome) layer;
 *  - exactly four `<activity-alias>`, one enabled, named as [Disguise] says, each with the launcher and share filters;
 *  - `Main` has no LAUNCHER, MAIN or SEND filter of its own.
 */
class DisguiseResourcesTest {

    private val app: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("androidApp/src/main")
    private val res = app.resolve("res")
    private val android = "http://schemas.android.com/apk/res/android"

    private fun manifest(): Element {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return f.newDocumentBuilder().parse(app.resolve("AndroidManifest.xml")).documentElement
    }

    private fun Element.attr(name: String): String? = getAttributeNS(android, name).takeIf { it.isNotEmpty() }

    private fun Element.kids(tag: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    private fun Element.filters(): List<Triple<Set<String>, Set<String>, Set<String>>> = kids("intent-filter").map { f ->
        Triple(
            f.kids("action").mapNotNull { it.attr("name") }.toSet(),
            f.kids("category").mapNotNull { it.attr("name") }.toSet(),
            f.kids("data").mapNotNull { it.attr("mimeType") }.toSet(),
        )
    }

    private fun application(): Element = manifest().kids("application").single()

    @Test
    fun exactlyFourAliasesNamedAsTheEnumOneEnabledAtInstall() {
        val aliases = application().kids("activity-alias")
        assertEquals(Disguise.entries.map { it.aliasName }, aliases.map { it.attr("name") })
        val enabled = aliases.filter { it.attr("enabled") != "false" }
        assertEquals(listOf(Disguise.atInstall.aliasName), enabled.map { it.attr("name") })
        for (a in aliases) assertEquals("true", a.attr("exported"), a.attr("name"))
    }

    @Test
    fun everyAliasHasTheLauncherAndBothShareFiltersAndTargetsMainActivity() {
        val app = application()
        val mainName = app.kids("activity").single { it.attr("name") == "app.fl.Main" }.attr("name")
        assertNotNull(mainName)
        for (a in app.kids("activity-alias")) {
            val name = a.attr("name")
            assertEquals("app.fl.Main", a.attr("targetActivity"), "$name: fully named, not relative")
            val filters = a.filters()
            assertEquals(3, filters.size, name)
            assertTrue(filters.any { (acts, cats, _) -> "android.intent.action.MAIN" in acts && "android.intent.category.LAUNCHER" in cats }, "$name launcher")
            for (action in listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")) {
                val f = filters.single { (acts, _, _) -> action in acts }
                assertEquals(setOf("android.intent.category.DEFAULT"), f.second, "$name $action")
                assertEquals(setOf("*/*"), f.third, "$name $action takes the same types Main had")
            }
            assertNotNull(a.attr("label"), name)
            assertNotNull(a.attr("icon"), name)
        }
    }

    @Test
    fun everyAliasComesAfterItsTargetActivity() {
        val app = application()
        val children = (0 until app.childNodes.length).map { app.childNodes.item(it) }.filterIsInstance<Element>()
        val at = children.indexOfFirst { it.tagName == "activity" && it.attr("name") == "app.fl.Main" }
        assertTrue(at >= 0)
        for (a in children.filter { it.tagName == "activity-alias" }) assertTrue(children.indexOf(a) > at, a.attr("name"))
    }

    @Test
    fun theActivityItselfHasNoLauncherOrShareFilter() {
        val main = application().kids("activity").single { it.attr("name") == "app.fl.Main" }
        assertTrue(main.kids("intent-filter").isEmpty(), "Main carries no intent filter")
    }

    @Test
    fun theThreeDisguisesAreNotNamedByTheAppsLabelOrIcon() {
        val app = application()
        val aliases = app.kids("activity-alias").associateBy { it.attr("name") }
        val own = aliases.getValue(Disguise.DEFAULT.aliasName)
        assertEquals("@string/app_name", own.attr("label"))
        for (d in Disguise.entries.drop(1)) {
            val a = aliases.getValue(d.aliasName)
            assertFalse(a.attr("label") == own.attr("label"), d.name)
            assertFalse(a.attr("icon") == own.attr("icon"), d.name)
        }
        val strings = res.resolve("values/strings.xml").readText()
        for (d in Disguise.entries.drop(1)) {
            val key = "disguise_${d.name.lowercase()}"
            assertTrue(Regex("""<string name="$key">${d.fallbackLabel}</string>""").containsMatchIn(strings), "$key says ${d.fallbackLabel}")
        }
    }

    @Test
    fun theAppsOwnEntryIsCairnWithTheCat() {
        val own = application().kids("activity-alias").single { it.attr("name") == Disguise.DEFAULT.aliasName }
        assertEquals("@string/app_name", own.attr("label"))
        assertEquals("@mipmap/ic_launcher", own.attr("icon"))
        assertEquals("@mipmap/ic_launcher_round", own.attr("roundIcon"))
        val strings = res.resolve("values/strings.xml").readText()
        assertTrue("""<string name="app_name">${Disguise.DEFAULT.fallbackLabel}</string>""" in strings)
        assertEquals("Cairn", Disguise.DEFAULT.fallbackLabel)
        assertEquals(VAULT_APP_NAME, Disguise.DEFAULT.fallbackLabel)
    }

    private fun pathData(xml: String) = Regex("""android:pathData="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()

    @Test
    fun theIconDrawablesCarryTheArtThatSettingsPreviews() {
        for (d in Disguise.entries.drop(1)) {
            val n = d.name.lowercase()
            val art = DisguiseArt.of(d)!!
            for (layer in listOf("foreground", "monochrome")) {
                val xml = res.resolve("drawable/ic_disguise_${n}_$layer.xml").readText()
                assertEquals(art.strokes + art.fills, pathData(xml), "$n $layer")
                val expected = if (layer == "monochrome") "#FFFFFFFF" else "#FF${java.lang.Long.toHexString(DisguiseArt.INK and 0xFFFFFF).uppercase()}"
                assertTrue(expected in xml, "$n $layer ink $expected")
            }
            val colors = res.resolve("values/colors.xml").readText()
            val bg = "#FF${java.lang.Long.toHexString(art.background and 0xFFFFFF).uppercase()}"
            assertTrue("""<color name="disguise_${n}_background">$bg</color>""" in colors, "$n background $bg")
        }
    }

    @Test
    fun everyDisguiseIconIsAnAdaptiveIconWithAThemedLayer() {
        for (d in Disguise.entries.drop(1)) {
            val n = d.name.lowercase()
            val xml = res.resolve("mipmap-anydpi-v26/ic_disguise_$n.xml").readText()
            assertTrue("<adaptive-icon" in xml)
            assertTrue("@color/disguise_${n}_background" in xml, n)
            assertTrue("@drawable/ic_disguise_${n}_foreground" in xml, n)
            assertTrue("@drawable/ic_disguise_${n}_monochrome" in xml, "$n needs the themed-icon layer")
        }
    }
}
