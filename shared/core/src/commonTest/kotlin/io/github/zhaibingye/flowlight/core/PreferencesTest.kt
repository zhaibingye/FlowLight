package io.github.zhaibingye.flowlight.core

import kotlin.test.*

class PreferencesTest {
    @Test fun onlyExplicitValuesOverrideFutureGlobalChanges() {
        val custom = DevicePreferences(Quality.P480, audio = false, stats = true)
        val current = SenderPreferences(audio = true, reconnect = false, appearance = Appearance.LIGHT)
        assertEquals(current.copy(quality = Quality.P480, audio = false, stats = true), custom.resolve(current))
        val changed = current.copy(quality = Quality.SOURCE, reconnect = true, encoding = Encoding.HEVC)
        assertEquals(changed.copy(quality = Quality.P480, audio = false, stats = true), custom.resolve(changed))
        assertEquals(changed, DevicePreferences().resolve(changed))
    }

    @Test fun unknownAndLegacyFieldsInheritRatherThanEnable() {
        val custom = DevicePreferences(Quality.AUTO, false, Encoding.AVC, null, true)
        assertEquals(custom, DevicePreferences.decode(custom.encode()))
        assertEquals(DevicePreferences(), DevicePreferences.decode(null))
        assertEquals(DevicePreferences(audio = false), DevicePreferences.decode("x|false|bad|maybe|1"))
        assertEquals(Appearance.SYSTEM, Appearance.from("invalid"))
        assertEquals(Appearance.DARK, Appearance.from("DARK"))
    }
}
