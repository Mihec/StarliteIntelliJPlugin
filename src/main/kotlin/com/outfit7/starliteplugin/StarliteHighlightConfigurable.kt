package com.outfit7.starliteplugin

import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBTextField
import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JColorChooser
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

class StarliteHighlightConfigurable : SearchableConfigurable {
    private var panel: JPanel? = null
    private var colorField: JBTextField? = null
    private var previewPanel: JPanel? = null

    override fun getId(): String = "com.outfit7.starliteplugin.highlighting"

    override fun getDisplayName(): String = "Starlite Plugin"

    override fun createComponent(): JComponent {
        if (panel != null) {
            return panel!!
        }

        val settings = StarliteHighlightSettings.getInstance()
        val field = JBTextField(settings.sPropertyMemberColorHex, 8)
        colorField = field

        val preview = JPanel().apply {
            preferredSize = java.awt.Dimension(24, 24)
        }
        previewPanel = preview

        val pickButton = JButton("Pick Color").apply {
            addActionListener {
                val selectedColor = JColorChooser.showDialog(
                    panel,
                    "Choose SPROPERTY Highlight Color",
                    StarliteColorUtil.parseHexColor(field.text) ?: settings.sPropertyMemberColor(),
                ) ?: return@addActionListener
                field.text = StarliteColorUtil.toHexColor(selectedColor)
                updatePreview(selectedColor)
            }
        }

        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updatePreviewFromText()
            override fun removeUpdate(e: DocumentEvent) = updatePreviewFromText()
            override fun changedUpdate(e: DocumentEvent) = updatePreviewFromText()
        })

        val inputRow = JPanel(BorderLayout(8, 0)).apply {
            add(preview, BorderLayout.WEST)
            add(field, BorderLayout.CENTER)
            add(pickButton, BorderLayout.EAST)
        }

        panel = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(JBLabel("SPROPERTY member color (hex):"), BorderLayout.NORTH)
            add(inputRow, BorderLayout.CENTER)
            add(
                JPanel(FlowLayout(FlowLayout.LEFT, 0, 8)).apply {
                    add(JBLabel("Default: ${StarliteHighlightSettings.DEFAULT_SPROPERTY_MEMBER_COLOR_HEX}"))
                },
                BorderLayout.SOUTH,
            )
        }

        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        val settingsColor = StarliteHighlightSettings.getInstance().sPropertyMemberColorHex
        val currentColor = StarliteColorUtil.normalizeHexColor(colorField?.text)
        return (currentColor ?: settingsColor) != settingsColor
    }

    override fun apply() {
        val field = colorField ?: return
        val normalized = StarliteColorUtil.normalizeHexColor(field.text)
        if (normalized == null) {
            throw ConfigurationException(
                "Invalid color value. Use hexadecimal RGB format, for example #0B7285.",
                "Invalid Color",
            )
        }

        StarliteHighlightSettings.getInstance().sPropertyMemberColorHex = normalized
        updatePreview(StarliteColorUtil.parseHexColor(normalized) ?: StarliteHighlightSettings.DEFAULT_SPROPERTY_MEMBER_COLOR)
    }

    override fun reset() {
        val settings = StarliteHighlightSettings.getInstance()
        colorField?.text = settings.sPropertyMemberColorHex
        updatePreview(settings.sPropertyMemberColor())
    }

    override fun disposeUIResources() {
        panel = null
        colorField = null
        previewPanel = null
    }

    private fun updatePreviewFromText() {
        val color = StarliteColorUtil.parseHexColor(colorField?.text) ?: PREVIEW_FALLBACK_COLOR
        updatePreview(color)
    }

    private fun updatePreview(color: Color) {
        previewPanel?.background = color
        previewPanel?.repaint()
    }

    companion object {
        private val PREVIEW_FALLBACK_COLOR = Color(0x888888)
    }
}
