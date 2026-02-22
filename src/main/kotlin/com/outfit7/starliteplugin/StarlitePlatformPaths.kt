package com.outfit7.starliteplugin

import com.intellij.openapi.util.SystemInfoRt
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object StarlitePlatformPaths {
    private const val PROJECT_PREFERENCES_FILE_NAME = "project_preferences.json"

    fun appDataRoot(): Path {
        val userHome = Paths.get(System.getProperty("user.home"))
        return when {
            SystemInfoRt.isMac -> userHome.resolve("Library").resolve("Application Support")
            SystemInfoRt.isWindows -> {
                val appData = System.getenv("APPDATA")?.trim().orEmpty()
                if (appData.isNotEmpty()) {
                    Paths.get(appData)
                } else {
                    userHome.resolve("AppData").resolve("Roaming")
                }
            }
            else -> {
                val xdgDataHome = System.getenv("XDG_DATA_HOME")?.trim().orEmpty()
                if (xdgDataHome.isNotEmpty()) {
                    Paths.get(xdgDataHome)
                } else {
                    userHome.resolve(".local").resolve("share")
                }
            }
        }
    }

    fun starliteRemoteSdkRoot(): Path = appDataRoot().resolve("Starlite").resolve("RemoteSDK")

    fun starliteShaderCompilerIncludeRoots(projectRoot: Path? = null): List<Path> {
        val sdkRoot = starliteRemoteSdkRoot()
        if (!Files.isDirectory(sdkRoot)) {
            return emptyList()
        }

        val versionDirectories = mutableListOf<Path>()
        Files.newDirectoryStream(sdkRoot).use { entries ->
            for (entry in entries) {
                if (Files.isDirectory(entry)) {
                    versionDirectories.add(entry)
                }
            }
        }

        versionDirectories.sortWith { left, right ->
            compareVersionNamesDescending(
                left.fileName.toString(),
                right.fileName.toString(),
            )
        }

        val editorVersion = editorVersionFromProjectPreferences(projectRoot)
        if (!editorVersion.isNullOrBlank()) {
            val matchingVersionDirectory = versionDirectories.firstOrNull { versionDirectory ->
                versionDirectory.fileName.toString().equals(editorVersion, ignoreCase = true)
            }
            if (matchingVersionDirectory != null) {
                val includeRoot = matchingVersionDirectory.resolve("tools").resolve("shadercompiler").resolve("include")
                if (Files.isDirectory(includeRoot)) {
                    return listOf(includeRoot)
                }
            }
        }

        val includeRoots = mutableListOf<Path>()
        for (versionDirectory in versionDirectories) {
            val includeRoot = versionDirectory.resolve("tools").resolve("shadercompiler").resolve("include")
            if (Files.isDirectory(includeRoot)) {
                includeRoots.add(includeRoot)
            }
        }
        return includeRoots
    }

    private fun compareVersionNamesDescending(left: String, right: String): Int {
        val leftSegments = versionSegments(left)
        val rightSegments = versionSegments(right)
        val maxSize = maxOf(leftSegments.size, rightSegments.size)

        for (index in 0 until maxSize) {
            val leftSegment = leftSegments.getOrElse(index) { 0 }
            val rightSegment = rightSegments.getOrElse(index) { 0 }
            if (leftSegment != rightSegment) {
                return rightSegment.compareTo(leftSegment)
            }
        }

        return right.compareTo(left, ignoreCase = true)
    }

    private fun versionSegments(version: String): List<Int> {
        val numericPrefix = buildString {
            for (character in version) {
                if (character.isDigit() || character == '.') {
                    append(character)
                } else {
                    break
                }
            }
        }.trim('.')

        if (numericPrefix.isEmpty()) {
            return emptyList()
        }

        return numericPrefix.split('.').mapNotNull { segment ->
            segment.toIntOrNull()
        }
    }

    private fun editorVersionFromProjectPreferences(projectRoot: Path?): String? {
        if (projectRoot == null) {
            return null
        }

        val projectPreferencesPath = projectRoot.resolve(PROJECT_PREFERENCES_FILE_NAME)
        if (!Files.isRegularFile(projectPreferencesPath)) {
            return null
        }

        val projectPreferencesJson = runCatching {
            Files.readString(projectPreferencesPath)
        }.getOrNull() ?: return null

        val projectConfig = extractJsonObjectValue(projectPreferencesJson, "project_config") ?: return null
        val editorConfigurationData = extractJsonObjectValue(projectConfig, "EditorConfigurationData") ?: return null
        return extractJsonStringValue(editorConfigurationData, "EditorVersion")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun extractJsonObjectValue(json: String, key: String): String? {
        val keyToken = "\"$key\""
        var searchIndex = 0

        while (searchIndex < json.length) {
            val keyIndex = json.indexOf(keyToken, searchIndex)
            if (keyIndex < 0) {
                return null
            }

            val colonIndex = json.indexOf(':', keyIndex + keyToken.length)
            if (colonIndex < 0) {
                return null
            }

            val valueStartIndex = firstNonWhitespaceIndex(json, colonIndex + 1) ?: return null
            if (json[valueStartIndex] != '{') {
                searchIndex = keyIndex + keyToken.length
                continue
            }

            val valueEndIndex = findMatchingObjectEnd(json, valueStartIndex) ?: return null
            return json.substring(valueStartIndex, valueEndIndex + 1)
        }

        return null
    }

    private fun extractJsonStringValue(json: String, key: String): String? {
        val keyToken = "\"$key\""
        var searchIndex = 0

        while (searchIndex < json.length) {
            val keyIndex = json.indexOf(keyToken, searchIndex)
            if (keyIndex < 0) {
                return null
            }

            val colonIndex = json.indexOf(':', keyIndex + keyToken.length)
            if (colonIndex < 0) {
                return null
            }

            val valueStartIndex = firstNonWhitespaceIndex(json, colonIndex + 1) ?: return null
            if (json[valueStartIndex] != '"') {
                searchIndex = keyIndex + keyToken.length
                continue
            }

            return readJsonStringValue(json, valueStartIndex)
        }

        return null
    }

    private fun readJsonStringValue(json: String, startingQuoteIndex: Int): String? {
        val result = StringBuilder()
        var index = startingQuoteIndex + 1
        var escaping = false

        while (index < json.length) {
            val character = json[index]
            if (escaping) {
                result.append(character)
                escaping = false
                index++
                continue
            }

            when (character) {
                '\\' -> escaping = true
                '"' -> return result.toString()
                else -> result.append(character)
            }

            index++
        }

        return null
    }

    private fun findMatchingObjectEnd(json: String, objectStartIndex: Int): Int? {
        var depth = 0
        var inString = false
        var escaping = false

        for (index in objectStartIndex until json.length) {
            val character = json[index]
            if (inString) {
                if (escaping) {
                    escaping = false
                } else if (character == '\\') {
                    escaping = true
                } else if (character == '"') {
                    inString = false
                }
                continue
            }

            when (character) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return index
                    }
                    if (depth < 0) {
                        return null
                    }
                }
            }
        }

        return null
    }

    private fun firstNonWhitespaceIndex(value: String, fromIndex: Int): Int? {
        for (index in fromIndex until value.length) {
            if (!value[index].isWhitespace()) {
                return index
            }
        }
        return null
    }
}
