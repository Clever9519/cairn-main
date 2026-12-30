package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P33.22: every mood reaches the iPhone whole (`IosCats` hands on `catFlat`). */
class CatFlatTest {

    private fun shapes(nodes: List<CatNode>): List<CatNode.Shape> = nodes.flatMap {
        when (it) {
            is CatNode.Shape -> listOf(it)
            is CatNode.Group -> shapes(it.children)
        }
    }

    @Test
    fun everyShapeOfEveryMoodIsThereWithItsPaint() {
        for (mood in CatMood.entries) {
            val want = shapes(catDrawing(mood))
            val got = catFlat(mood)
            assertTrue(got.size > 3, "$mood")
            assertEquals(want.size, got.size, "$mood")
            for ((i, shape) in got.withIndex()) {
                assertEquals(want[i].fill != null, shape.fill != null, "$mood $i")
                assertEquals(want[i].pen?.width, shape.pen?.width, "$mood $i")
                if (shape.form == CatFlatForm.PATH) assertEquals(CatFlatOp.MOVE, shape.commands.first().op, "$mood $i")
                else assertTrue(shape.width > 0 && shape.height > 0, "$mood $i")
            }
            assertEquals(CatFlatShade.DISC, got.first().fill!!.shade, "$mood")
        }
    }

    @Test
    fun relativeAndShortCommandsBecomeAbsolute() {
        val line = flatCommands("M10 20v3.5h-4Z")
        assertEquals(listOf(CatFlatOp.MOVE, CatFlatOp.LINE, CatFlatOp.LINE, CatFlatOp.CLOSE), line.map { it.op })
        assertEquals(10f to 23.5f, line[1].x to line[1].y)
        assertEquals(6f to 23.5f, line[2].x to line[2].y)
        val curve = flatCommands("M1 2 Q3 4 5 6 C7 8 9 10 11 12")
        assertEquals(CatFlatCommand(CatFlatOp.QUAD, 5f, 6f, 3f, 4f), curve[1])
        assertEquals(CatFlatCommand(CatFlatOp.CUBIC, 11f, 12f, 7f, 8f, 9f, 10f), curve[2])
    }

    @Test
    fun thePartsThatLiveKeepTheirPoint() {
        fun moves(mood: CatMood) = catFlat(mood).flatMap { it.steps }.map { it.move }.toSet()
        assertTrue(CatFlatMove.PAW in moves(CatMood.HELLO))
        assertTrue(CatFlatMove.JUMP in moves(CatMood.SAVED) && CatFlatMove.SHADOW in moves(CatMood.SAVED))
        assertTrue(CatFlatMove.LOOK in moves(CatMood.NOTHING_FOUND))
        val tail = catFlat(CatMood.ON_GUARD).flatMap { it.steps }.filter { it.move == CatFlatMove.TAIL }
        assertTrue(tail.isEmpty() || tail.all { it.x == CatPart.TAIL.x && it.y == CatPart.TAIL.y })
    }
}
