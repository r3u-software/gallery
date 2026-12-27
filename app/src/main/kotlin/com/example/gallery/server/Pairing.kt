package com.example.gallery.server

import java.security.MessageDigest

/** Decides whether a browser key, given as its SHA-256 hex, was paired with this phone. */
fun interface PairingVerifier {
    fun accepts(keyHash: String): Boolean
}

object PairingHash {
    /** Lowercase SHA-256 hex. Browser keys are long random values, so no salt is needed. */
    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/** The hashes of the browsers paired with this phone. The app refreshes it from the pairing script. */
class PairedKeys : PairingVerifier {
    @Volatile
    private var hashes: List<String> = emptyList()

    fun replace(newHashes: Collection<String>) {
        hashes = newHashes.map { it.trim().lowercase() }.filter { it.length == 64 }.distinct()
    }

    fun count(): Int = hashes.size

    override fun accepts(keyHash: String): Boolean {
        val candidate = keyHash.toByteArray(Charsets.UTF_8)
        var found = false
        for (h in hashes) {
            // No early exit: every stored hash is compared, so timing does not reveal which one matched.
            if (MessageDigest.isEqual(candidate, h.toByteArray(Charsets.UTF_8))) found = true
        }
        return found
    }
}
