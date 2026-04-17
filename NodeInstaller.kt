// ============================================================
// NodeInstaller.kt
// Extracts bundled Node.js + OpenClaw assets from APK assets/
// into app's internal storage (filesDir), idempotently.
// ============================================================
package com.openclaw.agent

import android.content.Context
import android.util.Log
import java.io.*
import java.security.MessageDigest

/**
 * Asset layout inside APK (assets/):
 *
 *   assets/
 *   ├── node/
 *   │   ├── bin/
 *   │   │   └── node          ← compiled ARM64 node binary (~15-20MB stripped)
 *   │   └── lib/
 *   │       └── node_modules/ ← npm global modules if any
 *   ├── openclaw/
 *   │   ├── index.js
 *   │   ├── package.json
 *   │   └── node_modules/     ← production deps pre-bundled
 *   └── manifest.sha256       ← checksums for idempotency check
 *
 * Node binary source options:
 *   A) Build from source targeting Android ARM64 (recommended for control)
 *   B) Use pre-built: https://github.com/nickvdyck/nodelay.android
 *   C) Use nodejs-mobile-react-native binaries (battle-tested, Apache 2.0)
 *      → https://github.com/nodejs-mobile/nodejs-mobile
 */
class NodeInstaller(private val ctx: Context) {

    private val TAG = "NodeInstaller"
    private val filesDir = ctx.filesDir

    // ── Public entry point ────────────────────────────────
    fun install(onProgress: (String) -> Unit) {
        onProgress("Checking existing install...")

        if (isInstallCurrent()) {
            onProgress("Already up to date")
            Log.i(TAG, "Install is current — skipping")
            return
        }

        onProgress("Extracting Node.js binary...")
        extractAssetDir("node", onProgress)

        onProgress("Making node executable...")
        setExecutable(File(filesDir, "node/bin/node"))

        onProgress("Extracting OpenClaw agent...")
        extractAssetDir("openclaw", onProgress)

        onProgress("Writing .env template...")
        writeDefaultEnv()

        onProgress("Saving install manifest...")
        saveManifestChecksum()

        onProgress("Done!")
    }

    // ── Idempotency check ─────────────────────────────────
    private fun isInstallCurrent(): Boolean {
        val manifestFile = File(filesDir, "manifest.sha256")
        if (!manifestFile.exists()) return false

        return try {
            val savedHash = manifestFile.readText().trim()
            val currentHash = computeAssetHash("manifest.sha256")
            savedHash == currentHash
        } catch (e: Exception) {
            false
        }
    }

    // ── Asset extraction ──────────────────────────────────
    private fun extractAssetDir(assetPath: String, onProgress: (String) -> Unit) {
        val assetList = ctx.assets.list(assetPath) ?: return
        val targetDir = File(filesDir, assetPath).also { it.mkdirs() }

        for (entry in assetList) {
            val subAssets = ctx.assets.list("$assetPath/$entry")
            if (!subAssets.isNullOrEmpty()) {
                // It's a directory — recurse
                extractAssetDir("$assetPath/$entry", onProgress)
            } else {
                // It's a file — copy it
                val src  = "$assetPath/$entry"
                val dest = File(targetDir, entry)
                onProgress("  → $entry")
                ctx.assets.open(src).use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output, bufferSize = 65536)
                    }
                }
            }
        }
    }

    private fun setExecutable(file: File) {
        if (file.exists()) {
            file.setExecutable(true, false)
            // Also chmod via shell for good measure
            Runtime.getRuntime().exec(arrayOf("chmod", "755", file.absolutePath)).waitFor()
        }
    }

    // ── Default .env ──────────────────────────────────────
    private fun writeDefaultEnv() {
        val envFile = File(filesDir, "openclaw/.env")
        if (envFile.exists()) return  // Don't overwrite user's config

        envFile.writeText("""
            PORT=3000
            HOST=127.0.0.1
            NODE_ENV=production
            LOG_LEVEL=warn
            MAX_CONCURRENT_TASKS=2
            UV_THREADPOOL_SIZE=2
            OPENAI_API_KEY=
            ANTHROPIC_API_KEY=
        """.trimIndent())
        envFile.setReadable(false, false)
        envFile.setReadable(true, true)   // Owner-only readable
    }

    // ── Checksum helpers ──────────────────────────────────
    private fun computeAssetHash(assetPath: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        ctx.assets.open(assetPath).use { stream ->
            val buf = ByteArray(8192)
            var n: Int
            while (stream.read(buf).also { n = it } != -1) {
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun saveManifestChecksum() {
        try {
            val hash = computeAssetHash("manifest.sha256")
            File(filesDir, "manifest.sha256").writeText(hash)
        } catch (e: Exception) {
            Log.w(TAG, "Could not save manifest: ${e.message}")
        }
    }
}
