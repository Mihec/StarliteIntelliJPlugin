package com.outfit7.starliteplugin

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import java.awt.Color

@State(
    name = "StarliteHighlightSettings",
    storages = [Storage("starlite-plugin.xml")],
)
class StarliteHighlightSettings : PersistentStateComponent<StarliteHighlightSettings.State> {
    data class State(
        var sPropertyMemberColorHex: String = DEFAULT_SPROPERTY_MEMBER_COLOR_HEX,
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        val normalizedColor = StarliteColorUtil.normalizeHexColor(state.sPropertyMemberColorHex)
        this.state = State(
            sPropertyMemberColorHex = normalizedColor ?: DEFAULT_SPROPERTY_MEMBER_COLOR_HEX,
        )
    }

    var sPropertyMemberColorHex: String
        get() = StarliteColorUtil.normalizeHexColor(state.sPropertyMemberColorHex) ?: DEFAULT_SPROPERTY_MEMBER_COLOR_HEX
        set(value) {
            state.sPropertyMemberColorHex =
                StarliteColorUtil.normalizeHexColor(value) ?: DEFAULT_SPROPERTY_MEMBER_COLOR_HEX
        }

    fun sPropertyMemberColor(): Color {
        return StarliteColorUtil.parseHexColor(sPropertyMemberColorHex) ?: DEFAULT_SPROPERTY_MEMBER_COLOR
    }

    companion object {
        const val DEFAULT_SPROPERTY_MEMBER_COLOR_HEX = "#0B7285"
        val DEFAULT_SPROPERTY_MEMBER_COLOR = Color(0x0B7285)

        fun getInstance(): StarliteHighlightSettings = service()
    }
}
