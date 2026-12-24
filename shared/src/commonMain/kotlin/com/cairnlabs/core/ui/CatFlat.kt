package com.cairnlabs.core.ui

import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser

/*
 * P33.22: the moods' drawing (CatMoods.kt) as plain values, for the iPhone's SwiftUI Canvas: one list of shapes in the
 * order they are painted, each with the moves that place it. Nothing is drawn a second time: a shape changed in
 * CatMoods.kt changes on both phones. In commonMain so that the tests reach it on a PC; iosMain's `IosCats` hands it on.
 */

enum class CatFlatOp { MOVE, LINE, QUAD, CUBIC, CLOSE }

/** One path command, absolute. [x], [y] is where it ends; a curve's control points come before it. */
data class CatFlatCommand(
    val op: CatFlatOp, val x: Float = 0f, val y: Float = 0f,
    val c1x: Float = 0f, val c1y: Float = 0f, val c2x: Float = 0f, val c2y: Float = 0f,
)

enum class CatFlatForm { PATH, OVAL, ROUND_BOX }

/**
 * A move of the canvas, in the order to make them. SHIFT moves by ([x], [y]); TURN turns [value] degrees about
 * ([x], [y]); GROW scales by [value]. The rest are the parts that live, about ([x], [y]), by the frame's own numbers.
 */
enum class CatFlatMove { SHIFT, TURN, GROW, TAIL, EYES, PAW, JUMP, SHADOW, LOOK }

data class CatFlatStep(val move: CatFlatMove, val x: Float = 0f, val y: Float = 0f, val value: Float = 0f)

/** FLAT is the one colour; DISC runs from ([x0], [y0]) to ([x1], [y1]); EYE runs out from ([x0], [y0]) to [radius]. */
enum class CatFlatShade { FLAT, DISC, EYE }

data class CatFlatPaint(
    val red: Float, val green: Float, val blue: Float, val alpha: Float, val shade: CatFlatShade = CatFlatShade.FLAT,
    val x0: Float = 0f, val y0: Float = 0f, val x1: Float = 0f, val y1: Float = 0f, val radius: Float = 0f,
)

data class CatFlatPen(val paint: CatFlatPaint, val width: Float, val roundCap: Boolean, val roundJoin: Boolean)

/** [commands] for a PATH; [x], [y], [width], [height] for an OVAL or ROUND_BOX ([corner] its corners). */
data class CatFlatShape(
    val form: CatFlatForm,
    val commands: List<CatFlatCommand>,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val corner: Float,
    val steps: List<CatFlatStep>,
    val fill: CatFlatPaint?,
    val pen: CatFlatPen?,
)

internal fun catFlat(mood: CatMood): List<CatFlatShape> {
    val out = mutableListOf<CatFlatShape>()
    fun walk(node: CatNode, above: List<CatFlatStep>) {
        when (node) {
            is CatNode.Group -> {
                val own = node.steps.map { step ->
                    when (step) {
                        is CatStep.Shift -> CatFlatStep(CatFlatMove.SHIFT, step.x, step.y)
                        is CatStep.Turn -> CatFlatStep(CatFlatMove.TURN, step.x, step.y, step.degrees)
                        is CatStep.Grow -> CatFlatStep(CatFlatMove.GROW, value = step.by)
                    }
                }
                val life = node.part?.let { CatFlatStep(flatMove(it), it.x, it.y) }
                val steps = above + own + listOfNotNull(life)
                for (child in node.children) walk(child, steps)
            }
            is CatNode.Shape -> out += flatShape(node, above)
        }
    }
    for (node in catDrawing(mood)) walk(node, emptyList())
    return out
}

private fun flatMove(part: CatPart): CatFlatMove = when (part) {
    CatPart.TAIL, CatPart.SAVED_TAIL, CatPart.ASK_TAIL, CatPart.LOOK_TAIL -> CatFlatMove.TAIL
    CatPart.EYES -> CatFlatMove.EYES
    CatPart.PAW -> CatFlatMove.PAW
    CatPart.JUMP -> CatFlatMove.JUMP
    CatPart.SHADOW -> CatFlatMove.SHADOW
    CatPart.LOOK -> CatFlatMove.LOOK
}

private fun flatPaint(ink: CatInk, alpha: Float, geom: CatGeom): CatFlatPaint {
    val color = catColor(ink)
    val flat = CatFlatPaint(color.red, color.green, color.blue, color.alpha * alpha)
    // The two gradients, measured across each circle's own box as CatMoods.kt's `brush` does.
    val circle = geom as? CatGeom.Circle ?: return flat
    return when (ink) {
        CatInk.DISC -> flat.copy(
            alpha = alpha, shade = CatFlatShade.DISC,
            x0 = circle.cx - circle.r, y0 = circle.cy - circle.r, x1 = circle.cx + circle.r, y1 = circle.cy + circle.r,
        )
        CatInk.EYE -> flat.copy(
            alpha = alpha, shade = CatFlatShade.EYE,
            x0 = circle.cx - 0.2f * circle.r, y0 = circle.cy - 0.3f * circle.r, radius = 1.5f * circle.r,
        )
        else -> flat
    }
}

private fun flatShape(shape: CatNode.Shape, steps: List<CatFlatStep>): CatFlatShape {
    val geom = shape.geom
    val fill = shape.fill?.let { flatPaint(it, shape.alpha, geom) }
    val pen = shape.pen?.let { CatFlatPen(flatPaint(it.ink, it.alpha, geom), it.width, roundCap = it.round, roundJoin = it.joined) }
    fun made(form: CatFlatForm, x: Float = 0f, y: Float = 0f, w: Float = 0f, h: Float = 0f, corner: Float = 0f, commands: List<CatFlatCommand> = emptyList()) =
        CatFlatShape(form, commands, x, y, w, h, corner, steps, fill, pen)
    return when (geom) {
        is CatGeom.Line -> made(CatFlatForm.PATH, commands = flatCommands(geom.d))
        is CatGeom.Circle -> made(CatFlatForm.OVAL, geom.cx - geom.r, geom.cy - geom.r, geom.r * 2, geom.r * 2)
        is CatGeom.Ellipse -> made(CatFlatForm.OVAL, geom.cx - geom.rx, geom.cy - geom.ry, geom.rx * 2, geom.ry * 2)
        is CatGeom.Box -> made(CatFlatForm.ROUND_BOX, geom.x, geom.y, geom.w, geom.h, geom.rx)
    }
}

/** The SVG path data in absolute commands. Only the commands the cat's shapes use; any other one is a mistake. */
internal fun flatCommands(d: String): List<CatFlatCommand> {
    val out = mutableListOf<CatFlatCommand>()
    var x = 0f
    var y = 0f
    var startX = 0f
    var startY = 0f
    fun add(command: CatFlatCommand) {
        out += command
        x = command.x
        y = command.y
    }
    fun move(toX: Float, toY: Float) {
        startX = toX
        startY = toY
        add(CatFlatCommand(CatFlatOp.MOVE, toX, toY))
    }
    fun line(toX: Float, toY: Float) = add(CatFlatCommand(CatFlatOp.LINE, toX, toY))
    for (node in PathParser().parsePathString(d).toNodes()) {
        when (node) {
            is PathNode.MoveTo -> move(node.x, node.y)
            is PathNode.RelativeMoveTo -> move(x + node.dx, y + node.dy)
            is PathNode.LineTo -> line(node.x, node.y)
            is PathNode.RelativeLineTo -> line(x + node.dx, y + node.dy)
            is PathNode.HorizontalTo -> line(node.x, y)
            is PathNode.RelativeHorizontalTo -> line(x + node.dx, y)
            is PathNode.VerticalTo -> line(x, node.y)
            is PathNode.RelativeVerticalTo -> line(x, y + node.dy)
            is PathNode.QuadTo -> add(CatFlatCommand(CatFlatOp.QUAD, node.x2, node.y2, node.x1, node.y1))
            is PathNode.CurveTo -> add(CatFlatCommand(CatFlatOp.CUBIC, node.x3, node.y3, node.x1, node.y1, node.x2, node.y2))
            is PathNode.Close -> {
                out += CatFlatCommand(CatFlatOp.CLOSE)
                x = startX
                y = startY
            }
            else -> error("a cat path command that the iPhone does not have")
        }
    }
    return out
}
