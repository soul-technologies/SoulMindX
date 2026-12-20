package com.soultechnologies.soulmindx.core

import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Enforces strong SHA-256 / SHA-512 integrity verification for downloaded plugins
 * and bundles. Rejects legacy SHA-1 hashes unless explicitly permitted.
 */
object IntegrityVerifier {
    sealed class Result {
        data class Verified(val algorithm: String) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun verify(file: File, integrityHeader: String, allowLegacySha1: Boolean = false): Result {
        val tokens = integrityHeader.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val sha512 = tokens.firstOrNull { it.startsWith("sha512-") }
        val sha256 = tokens.firstOrNull { it.startsWith("sha256-") }
        val sha1 = tokens.firstOrNull { it.startsWith("sha1-") || it.startsWith("sha1hex-") }

        val (algorithm, expectedRaw, isHex) = when {
            sha512 != null -> Triple("SHA-512", sha512.substringAfter('-'), false)
            sha256 != null -> Triple("SHA-256", sha256.substringAfter('-'), false)
            sha1 != null && allowLegacySha1 -> Triple("SHA-1", sha1.substringAfter('-'), sha1.startsWith("sha1hex-"))
            sha1 != null -> return Result.Rejected("Legacy SHA-1 integrity hash rejected; SHA-256 or SHA-512 required.")
            else -> return Result.Rejected("Missing supported integrity hash (SHA-256 or SHA-512).")
        }

        return runCatching {
            val digest = MessageDigest.getInstance(algorithm)
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val expectedBytes = if (isHex) {
                require(Regex("[a-fA-F0-9]{40}").matches(expectedRaw)) { "Malformed SHA-1 hex digest" }
                expectedRaw.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            } else {
                Base64.getDecoder().decode(expectedRaw)
            }
            if (MessageDigest.isEqual(digest.digest(), expectedBytes)) {
                Result.Verified(algorithm)
            } else {
                Result.Rejected("Integrity digest mismatch ($algorithm).")
            }
        }.getOrElse { error ->
            AppLogger.warn("IntegrityVerifier", "Failed to verify ${file.name}", error)
            Result.Rejected("Integrity check error: ${error.message ?: "invalid digest"}")
        }
    }
}
