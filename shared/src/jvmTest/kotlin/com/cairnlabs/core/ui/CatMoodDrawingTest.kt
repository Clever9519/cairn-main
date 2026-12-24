package com.cairnlabs.core.ui

import androidx.compose.ui.graphics.Color
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * P36.5: the drawn moods are the approved ones. The app's shapes are written out as SVG (build/cat/, with a sheet
 * at 40, 88 and 160 dp on light and dark) and compared, element by element, with the source drawings that
 * moods-v3.py made. The test setup has no Skia runtime, so this checks the numbers, not Compose's own pixels.
 */
class CatMoodDrawingTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/design").isDirectory }

    /** One drawn element: its shape and paint, with the place it ends up (all the transforms above it). */
    private data class Leaf(val words: String, val numbers: List<Double>)

    @Test
    fun everyMoodIsTheSourceDrawing() {
        val page = File(root, "docs/design/mascot-draft/moods-v3.html").readText()
        val source = Regex("(?s)<svg.*?</svg>").findAll(page).map { it.value }.toList()
        assertEquals(CatMood.entries.size, source.size)
        val drawn = CatMood.entries.map(::svg)
        write(drawn)
        for ((mood, pair) in CatMood.entries.zip(source.zip(drawn))) {
            val want = leaves(pair.first)
            val got = leaves(pair.second)
            assertEquals(want.map { it.words }, got.map { it.words }, "$mood: shapes and paints")
            for ((i, leaf) in want.withIndex()) {
                val other = got[i].numbers
                assertTrue(
                    leaf.numbers.size == other.size && leaf.numbers.indices.all { abs(leaf.numbers[it] - other[it]) < 0.02 },
                    "$mood element $i (${leaf.words}): source ${leaf.numbers}, app $other",
                )
            }
        }
    }

    private fun write(drawn: List<String>) {
        val out = File(root, "build/cat").apply { mkdirs() }
        CatMood.entries.zip(drawn).forEach { (mood, svg) -> File(out, "${mood.name.lowercase()}.svg").writeText(svg) }
        val rows = listOf("#F6F1EC" to "#1A0E07", "#0E0B0A" to "#FBF5F0").joinToString("") { (ground, ink) ->
            listOf(40, 88, 160).joinToString("") { size ->
                val cats = drawn.withIndex().joinToString("") { (n, svg) ->
                    // Each copy of a gradient needs its own id on one page.
                    val own = svg.replace("#vg", "#vg$n-$size").replace("id=\"vg", "id=\"vg$n-$size")
                        .replace("#ve", "#ve$n-$size").replace("id=\"ve", "id=\"ve$n-$size")
                    "<div style=\"width:${size}px\">" + own.replace("<svg ", "<svg width=\"$size\" height=\"$size\" ") + "</div>"
                }
                "<div style=\"display:flex;gap:14px;padding:10px 14px;background:$ground;color:$ink;font:12px Arial\">" +
                    "<span style=\"width:26px\">$size</span>$cats</div>"
            }
        }
        File(out, "sheet.html").writeText("<!doctype html><meta charset=\"utf-8\"><body style=\"margin:0;width:1460px\">$rows")
    }

    private fun hex(color: Color) = "#%02X%02X%02X".format((color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())

    private fun paint(ink: CatInk) = when (ink) {
        CatInk.DISC -> "url(#vg)"
        CatInk.EYE -> "url(#ve)"
        else -> hex(catColor(ink))
    }

    private fun svg(mood: CatMood): String {
        fun node(node: CatNode): String = when (node) {
            is CatNode.Group -> "<g transform=\"" + node.steps.joinToString(" ") {
                when (it) {
                    is CatStep.Shift -> "translate(${it.x} ${it.y})"
                    is CatStep.Turn -> "rotate(${it.degrees} ${it.x} ${it.y})"
                    is CatStep.Grow -> "scale(${it.by})"
                }
            } + "\">" + node.children.joinToString("", transform = ::node) + "</g>"
            is CatNode.Shape -> {
                val fill = node.fill?.let { "fill=\"${paint(it)}\" fill-opacity=\"${catColor(it).alpha}\"" } ?: "fill=\"none\""
                val pen = node.pen?.let {
                    " stroke=\"${paint(it.ink)}\" stroke-width=\"${it.width}\" stroke-opacity=\"${catColor(it.ink).alpha * it.alpha}\"" +
                        (if (it.round) " stroke-linecap=\"round\"" else "") + (if (it.joined) " stroke-linejoin=\"round\"" else "")
                }.orEmpty()
                val paints = "$fill$pen opacity=\"${node.alpha}\""
                when (val g = node.geom) {
                    is CatGeom.Line -> "<path d=\"${g.d}\" $paints/>"
                    is CatGeom.Circle -> "<circle cx=\"${g.cx}\" cy=\"${g.cy}\" r=\"${g.r}\" $paints/>"
                    is CatGeom.Ellipse -> "<ellipse cx=\"${g.cx}\" cy=\"${g.cy}\" rx=\"${g.rx}\" ry=\"${g.ry}\" $paints/>"
                    is CatGeom.Box -> "<rect x=\"${g.x}\" y=\"${g.y}\" width=\"${g.w}\" height=\"${g.h}\" rx=\"${g.rx}\" $paints/>"
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><defs>" +
            "<linearGradient id=\"vg\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#FF5A1F\"/><stop offset=\"1\" stop-color=\"#FFA53A\"/></linearGradient>" +
            "<radialGradient id=\"ve\" cx=\".4\" cy=\".35\" r=\".75\"><stop offset=\"0\" stop-color=\"#FFE08A\"/><stop offset=\"1\" stop-color=\"#FFB13B\"/></radialGradient></defs>" +
            catDrawing(mood).joinToString("", transform = ::node) + "</svg>"
    }

    /** a, b, c, d, e, f as in SVG's matrix(). */
    private fun times(m: DoubleArray, n: DoubleArray) = doubleArrayOf(
        m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1],
        m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
        m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5],
    )

    private fun numbers(text: String) = Regex("-?(\\d+\\.?\\d*|\\.\\d+)").findAll(text).map { it.value.toDouble() }.toList()

    private fun matrix(transform: String): DoubleArray {
        var m = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        for (step in Regex("(\\w+)\\(([^)]*)\\)").findAll(transform)) {
            val v = numbers(step.groupValues[2])
            when (step.groupValues[1]) {
                "translate" -> m = times(m, doubleArrayOf(1.0, 0.0, 0.0, 1.0, v[0], v.getOrElse(1) { 0.0 }))
                "scale" -> m = times(m, doubleArrayOf(v[0], 0.0, 0.0, v.getOrElse(1) { v[0] }, 0.0, 0.0))
                "rotate" -> {
                    val r = Math.toRadians(v[0])
                    val (x, y) = v.getOrElse(1) { 0.0 } to v.getOrElse(2) { 0.0 }
                    m = times(m, doubleArrayOf(1.0, 0.0, 0.0, 1.0, x, y))
                    m = times(m, doubleArrayOf(cos(r), sin(r), -sin(r), cos(r), 0.0, 0.0))
                    m = times(m, doubleArrayOf(1.0, 0.0, 0.0, 1.0, -x, -y))
                }
                else -> error("unknown transform ${step.value}")
            }
        }
        return m
    }

    private fun leaves(svg: String): List<Leaf> {
        val found = mutableListOf<Leaf>()
        fun walk(e: Element, above: DoubleArray) {
            val here = times(above, matrix(e.getAttribute("transform")))
            when (e.tagName) {
                "defs" -> return
                "svg", "g" -> {
                    for (i in 0 until e.childNodes.length) (e.childNodes.item(i) as? Element)?.let { walk(it, here) }
                    return
                }
            }
            fun attr(name: String, otherwise: String) = e.getAttribute(name).ifEmpty { otherwise }
            val numbers = here.toMutableList()
            val whole = attr("opacity", "1").toDouble()
            fun ink(value: String, opacity: String): String = when {
                value == "none" -> "none"
                value.startsWith("url(#vg") -> "disc".also { numbers += whole }
                value.startsWith("url(#ve") -> "eye".also { numbers += whole }
                value.startsWith("rgba") -> {
                    val v = numbers(value)
                    numbers += v[3] * attr(opacity, "1").toDouble() * whole
                    "#%02X%02X%02X".format(v[0].toInt(), v[1].toInt(), v[2].toInt())
                }
                else -> value.uppercase().also { numbers += attr(opacity, "1").toDouble() * whole }
            }
            var words = e.tagName
            // Straight strokes such as toe lines enclose nothing, so SVG's default black fill shows nothing there.
            val flat = e.tagName == "path" && e.getAttribute("d").filter { it.isLetter() }.let { d -> d == "ML" || d.all { it in "Mvh" } }
            words += " fill=" + ink(if (flat) "none" else attr("fill", "#000000"), "fill-opacity")
            val stroke = ink(attr("stroke", "none"), "stroke-opacity")
            words += " stroke=$stroke"
            if (stroke != "none") {
                words += " cap=" + attr("stroke-linecap", "butt") + " join=" + attr("stroke-linejoin", "miter")
                numbers += attr("stroke-width", "1").toDouble()
            }
            if (e.tagName == "path") {
                words += " " + e.getAttribute("d").filter { it.isLetter() }
                numbers += numbers(e.getAttribute("d"))
            } else {
                for (name in listOf("cx", "cy", "r", "x", "y", "width", "height", "rx", "ry")) {
                    if (e.hasAttribute(name)) numbers += e.getAttribute(name).toDouble()
                }
            }
            found += Leaf(words, numbers)
        }
        walk(DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.byteInputStream()).documentElement, matrix(""))
        return found
    }
}
