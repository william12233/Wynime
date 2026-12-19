package com.wynime.app.mode

import kotlin.test.Test
import kotlin.test.assertEquals

class AppModeControllerTest {
    @Test
    fun `starts in general mode`() {
        assertEquals(AppMode.General, AppModeController().mode.value)
    }

    @Test
    fun `toggle switches between general and mature`() {
        val controller = AppModeController()
        controller.toggle()
        assertEquals(AppMode.Mature, controller.mode.value)
        controller.toggle()
        assertEquals(AppMode.General, controller.mode.value)
    }

    @Test
    fun `switchTo sets the mode directly`() {
        val controller = AppModeController()
        controller.switchTo(AppMode.Mature)
        assertEquals(AppMode.Mature, controller.mode.value)
        controller.switchTo(AppMode.General)
        assertEquals(AppMode.General, controller.mode.value)
    }
}
