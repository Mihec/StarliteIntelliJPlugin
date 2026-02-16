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
        var sFunctionColorHex: String = DEFAULT_SFUNCTION_COLOR_HEX,
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        val normalizedSPropertyColor = StarliteColorUtil.normalizeHexColor(state.sPropertyMemberColorHex)
        val normalizedSFunctionColor = StarliteColorUtil.normalizeHexColor(state.sFunctionColorHex)
        this.state = State(
            sPropertyMemberColorHex = normalizedSPropertyColor ?: DEFAULT_SPROPERTY_MEMBER_COLOR_HEX,
            sFunctionColorHex = normalizedSFunctionColor ?: DEFAULT_SFUNCTION_COLOR_HEX,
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

    var sFunctionColorHex: String
        get() = StarliteColorUtil.normalizeHexColor(state.sFunctionColorHex) ?: DEFAULT_SFUNCTION_COLOR_HEX
        set(value) {
            state.sFunctionColorHex = StarliteColorUtil.normalizeHexColor(value) ?: DEFAULT_SFUNCTION_COLOR_HEX
        }

    fun sFunctionColor(): Color {
        return StarliteColorUtil.parseHexColor(sFunctionColorHex) ?: DEFAULT_SFUNCTION_COLOR
    }

    companion object {
        const val DEFAULT_SPROPERTY_MEMBER_COLOR_HEX = "#0B7285"
        const val DEFAULT_SFUNCTION_COLOR_HEX = DEFAULT_SPROPERTY_MEMBER_COLOR_HEX
        val DEFAULT_SPROPERTY_MEMBER_COLOR = Color(0x0B7285)
        val DEFAULT_SFUNCTION_COLOR = DEFAULT_SPROPERTY_MEMBER_COLOR

        fun getInstance(): StarliteHighlightSettings = service()
    }
}
