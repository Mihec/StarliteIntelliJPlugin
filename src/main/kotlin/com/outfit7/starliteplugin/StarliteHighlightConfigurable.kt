package com.outfit7.starliteplugin

import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBTextField
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JColorChooser
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

class StarliteHighlightConfigurable : SearchableConfigurable {
    private var panel: JPanel? = null

    private var sPropertyColorField: JBTextField? = null
    private var sPropertyPreviewPanel: JPanel? = null

    private var sFunctionColorField: JBTextField? = null
    private var sFunctionPreviewPanel: JPanel? = null

    override fun getId(): String = "com.outfit7.starliteplugin.highlighting"

    override fun getDisplayName(): String = "Starlite Plugin"

    override fun createComponent(): JComponent {
        if (panel != null) {
            return panel!!
        }

        val settings = StarliteHighlightSettings.getInstance()

        val sPropertyRow = createColorRow(
            labelText = "SPROPERTY member color (hex):",
            defaultHex = StarliteHighlightSettings.DEFAULT_SPROPERTY_MEMBER_COLOR_HEX,
            initialHex = settings.sPropertyMemberColorHex,
            initialColor = settings.sPropertyMemberColor(),
            dialogTitle = "Choose SPROPERTY Highlight Color",
        )
        sPropertyColorField = sPropertyRow.field
        sPropertyPreviewPanel = sPropertyRow.preview

        val sFunctionRow = createColorRow(
            labelText = "SFUNCTION color (hex):",
            defaultHex = StarliteHighlightSettings.DEFAULT_SFUNCTION_COLOR_HEX,
            initialHex = settings.sFunctionColorHex,
            initialColor = settings.sFunctionColor(),
            dialogTitle = "Choose SFUNCTION Highlight Color",
        )
        sFunctionColorField = sFunctionRow.field
        sFunctionPreviewPanel = sFunctionRow.preview

        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(sPropertyRow.panel)
            add(Box.createRigidArea(Dimension(0, 8)))
            add(sFunctionRow.panel)
        }

        panel = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(content, BorderLayout.NORTH)
        }

        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        val settings = StarliteHighlightSettings.getInstance()
        val currentSProperty = StarliteColorUtil.normalizeHexColor(sPropertyColorField?.text)
        val currentSFunction = StarliteColorUtil.normalizeHexColor(sFunctionColorField?.text)

        return (currentSProperty ?: settings.sPropertyMemberColorHex) != settings.sPropertyMemberColorHex ||
            (currentSFunction ?: settings.sFunctionColorHex) != settings.sFunctionColorHex
    }

    override fun apply() {
        val normalizedSProperty = requireValidHexColor(
            value = sPropertyColorField?.text,
            fieldName = "SPROPERTY member color",
        )
        val normalizedSFunction = requireValidHexColor(
            value = sFunctionColorField?.text,
            fieldName = "SFUNCTION color",
        )

        val settings = StarliteHighlightSettings.getInstance()
        settings.sPropertyMemberColorHex = normalizedSProperty
        settings.sFunctionColorHex = normalizedSFunction

        updatePreview(sPropertyPreviewPanel, settings.sPropertyMemberColor())
        updatePreview(sFunctionPreviewPanel, settings.sFunctionColor())
    }

    override fun reset() {
        val settings = StarliteHighlightSettings.getInstance()

        sPropertyColorField?.text = settings.sPropertyMemberColorHex
        updatePreview(sPropertyPreviewPanel, settings.sPropertyMemberColor())

        sFunctionColorField?.text = settings.sFunctionColorHex
        updatePreview(sFunctionPreviewPanel, settings.sFunctionColor())
    }

    override fun disposeUIResources() {
        panel = null
        sPropertyColorField = null
        sPropertyPreviewPanel = null
        sFunctionColorField = null
        sFunctionPreviewPanel = null
    }

    private fun createColorRow(
        labelText: String,
        defaultHex: String,
        initialHex: String,
        initialColor: Color,
        dialogTitle: String,
    ): ColorRowComponents {
        val field = JBTextField(initialHex, 8)
        val preview = JPanel().apply {
            preferredSize = Dimension(24, 24)
        }

        val pickButton = JButton("Pick Color").apply {
            addActionListener {
                val selectedColor = JColorChooser.showDialog(
                    panel,
                    dialogTitle,
                    StarliteColorUtil.parseHexColor(field.text) ?: initialColor,
                ) ?: return@addActionListener
                field.text = StarliteColorUtil.toHexColor(selectedColor)
                updatePreview(preview, selectedColor)
            }
        }

        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updatePreviewFromText(field, preview)
            override fun removeUpdate(e: DocumentEvent) = updatePreviewFromText(field, preview)
            override fun changedUpdate(e: DocumentEvent) = updatePreviewFromText(field, preview)
        })

        val inputRow = JPanel(BorderLayout(8, 0)).apply {
            add(preview, BorderLayout.WEST)
            add(field, BorderLayout.CENTER)
            add(pickButton, BorderLayout.EAST)
        }

        val rowPanel = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(JBLabel(labelText), BorderLayout.NORTH)
            add(inputRow, BorderLayout.CENTER)
            add(
                JPanel(FlowLayout(FlowLayout.LEFT, 0, 8)).apply {
                    add(JBLabel("Default: $defaultHex"))
                },
                BorderLayout.SOUTH,
            )
        }

        return ColorRowComponents(rowPanel, field, preview)
    }

    private fun requireValidHexColor(value: String?, fieldName: String): String {
        return StarliteColorUtil.normalizeHexColor(value) ?: throw ConfigurationException(
            "Invalid value for $fieldName. Use hexadecimal RGB format, for example #0B7285.",
            "Invalid Color",
        )
    }

    private fun updatePreviewFromText(field: JBTextField, preview: JPanel) {
        val color = StarliteColorUtil.parseHexColor(field.text) ?: PREVIEW_FALLBACK_COLOR
        updatePreview(preview, color)
    }

    private fun updatePreview(preview: JPanel?, color: Color) {
        preview?.background = color
        preview?.repaint()
    }

    private data class ColorRowComponents(
        val panel: JPanel,
        val field: JBTextField,
        val preview: JPanel,
    )

    companion object {
        private val PREVIEW_FALLBACK_COLOR = Color(0x888888)
    }
}
