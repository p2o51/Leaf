package dev.chenwuyi.leaf.ui.component

import androidx.compose.foundation.ExperimentalFoundationApi
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class ClearOfBarsTest {
    private val spec = ClearOfBars(top = { 100f }, bottom = { 200f })

    @Test
    fun should_stayPut_when_theLineIsBetweenTheBars() = assertEquals(0f, spec.calculateScrollDistance(400f, 60f, 1000f), 0f)

    @Test
    fun should_scrollUpClear_when_theLineIsBehindTheTools() = assertEquals(110f, spec.calculateScrollDistance(850f, 60f, 1000f), 0f)

    @Test
    fun should_scrollDownClear_when_theLineIsBehindTheTopBar() = assertEquals(-60f, spec.calculateScrollDistance(40f, 60f, 1000f), 0f)

    @Test
    fun should_stayPut_when_theBlockIsTallerThanTheRoom() = assertEquals(0f, spec.calculateScrollDistance(50f, 900f, 1000f), 0f)
}
