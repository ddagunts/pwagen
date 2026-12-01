/*
 * Copyright (C) 2026 pwagen contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.pwagen.app.data

import dev.pwagen.app.PackageNaming
import dev.pwagen.config.PwaConfig
import kotlinx.serialization.builtins.ListSerializer
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Reads and writes pwagen's backup bundle.
 *
 * The bundle is self-contained — definitions *and* icon bytes — because the
 * generator has no network access and so could not re-fetch an icon on a new
 * device even if it wanted to.
 *
 * It deliberately does **not** contain the signing key. That key is
 * non-exportable by construction; it lives in the device's secure hardware and
 * cannot be put in a file. Restoring on a new device mints a fresh key and
 * regenerates every app, which works because package names are derived
 * deterministically from each site's host and so come out identical.
 */
class BackupManager(private val repository: PwaRepository) {

    /**
     * Writes a bundle holding every web app, or only those named by
     * [packageNames].
     *
     * A single web app is written in exactly the same container as the whole
     * set — a one-element list — so there is one format to read and [import]
     * needs no second path. It also means a bundle someone sends you can be
     * taken apart and passed on one app at a time.
     */
    fun export(destination: OutputStream, packageNames: Set<String>? = null) {
        val entries = repository.load()
            .filter { packageNames == null || it.packageName in packageNames }

        ZipOutputStream(destination).use { zip ->
            zip.putNextEntry(ZipEntry(CONFIG_ENTRY))
            zip.write(
                PwaConfig.json
                    .encodeToString(ListSerializer(PwaConfig.serializer()), entries)
                    .toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()

            val wanted = entries.map { it.packageName }.toSet()
            for ((packageName, png) in repository.allIcons()) {
                if (packageName !in wanted) continue
                zip.putNextEntry(ZipEntry("$ICONS_PREFIX$packageName.png"))
                zip.write(png)
                zip.closeEntry()
            }
        }
    }

    /**
     * Merges a bundle into the current set, replacing any web app whose package
     * name matches.
     *
     * The same call handles a whole-set backup and a single exported web app,
     * since [export] writes both the same way.
     *
     * @return the definitions restored.
     */
    fun import(source: InputStream): List<PwaConfig> {
        var restored: List<PwaConfig> = emptyList()
        val icons = mutableMapOf<String, ByteArray>()

        ZipInputStream(source).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when {
                    entry.name == CONFIG_ENTRY -> {
                        restored = PwaConfig.json.decodeFromString(
                            ListSerializer(PwaConfig.serializer()),
                            zip.readBytes().toString(Charsets.UTF_8),
                        )
                    }

                    entry.name.startsWith(ICONS_PREFIX) && entry.name.endsWith(".png") -> {
                        val packageName = entry.name
                            .removePrefix(ICONS_PREFIX)
                            .removeSuffix(".png")
                        icons[packageName] = zip.readBytes()
                    }
                }
                zip.closeEntry()
            }
        }

        // A bundle is a file from outside the app, and package names become
        // file names under filesDir. Refuse the whole bundle rather than
        // importing part of it, so a bad file cannot half-apply.
        restored.firstOrNull { !PackageNaming.isValid(it.packageName) }?.let {
            throw IllegalArgumentException("Not a valid package name: ${it.packageName}")
        }

        val restoredNames = restored.map { it.packageName }.toSet()
        val merged = repository.load().filterNot { it.packageName in restoredNames } + restored
        repository.save(merged)

        // Only icons belonging to a web app in this bundle. That also keeps an
        // entry name such as "icons/../x.png" from reaching the file system.
        for ((packageName, png) in icons) {
            if (packageName in restoredNames) repository.saveIcon(packageName, png)
        }
        return restored
    }

    private companion object {
        const val CONFIG_ENTRY = "config.json"
        const val ICONS_PREFIX = "icons/"
    }
}
