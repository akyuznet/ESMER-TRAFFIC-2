package com.rfsentinel.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CarMessagesTest {

    @Test
    fun spokenRepliesMapToCommands() {
        assertEquals(CarMessages.Command.MUTE, CarMessages.command("Mute"))
        assertEquals(CarMessages.Command.MUTE, CarMessages.command("please be quiet"))
        assertEquals(CarMessages.Command.MUTE, CarMessages.command("Snooze alerts."))
        assertEquals(CarMessages.Command.NONE, CarMessages.command("ok thanks"))
        assertEquals(CarMessages.Command.NONE, CarMessages.command("don't mute"))
        assertEquals(CarMessages.Command.NONE, CarMessages.command("do not ignore that"))
        assertEquals(CarMessages.Command.NONE, CarMessages.command(null))
        assertEquals(CarMessages.Command.NONE, CarMessages.command("muted")) // whole words only
    }
}
