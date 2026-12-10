package com.carlink.core.detect

/** What an iPhone says about itself in a CarPlay session (AirPlay SETUP `name`, `model`, `osVersion`). */
data class PhonePeer(val name: String, val model: String, val osVersion: String) {
    /** "iPhone 12 mini · iOS 26.5.2", whatever part is known; null when neither is. */
    fun detail(): String? = listOfNotNull(PhoneIdentity.modelName(model), osVersion.takeIf { it.isNotBlank() }?.let { "iOS $it" })
        .joinToString(" · ").ifEmpty { null }
}

object PhoneIdentity {
    // Bluetooth and AirPlay name an unnamed iPhone "iPhone", then "iPhone (2)" for a second one.
    // Android Auto's discovery names an unnamed phone "Android".
    private val generic = Regex("(?i)(iPhone|Android( phone)?)( \\(\\d+\\))?")

    fun isGeneric(name: String?): Boolean = name.isNullOrBlank() || generic.matches(name.trim())

    // shortcut: iPhone 7 to 17 only; an unlisted model falls back to "iPhone", extend with each new release.
    private val models = mapOf(
        "iPhone9,1" to "iPhone 7", "iPhone9,3" to "iPhone 7", "iPhone9,2" to "iPhone 7 Plus", "iPhone9,4" to "iPhone 7 Plus",
        "iPhone10,1" to "iPhone 8", "iPhone10,4" to "iPhone 8", "iPhone10,2" to "iPhone 8 Plus", "iPhone10,5" to "iPhone 8 Plus",
        "iPhone10,3" to "iPhone X", "iPhone10,6" to "iPhone X",
        "iPhone11,2" to "iPhone XS", "iPhone11,4" to "iPhone XS Max", "iPhone11,6" to "iPhone XS Max", "iPhone11,8" to "iPhone XR",
        "iPhone12,1" to "iPhone 11", "iPhone12,3" to "iPhone 11 Pro", "iPhone12,5" to "iPhone 11 Pro Max",
        "iPhone12,8" to "iPhone SE (2nd gen)",
        "iPhone13,1" to "iPhone 12 mini", "iPhone13,2" to "iPhone 12", "iPhone13,3" to "iPhone 12 Pro",
        "iPhone13,4" to "iPhone 12 Pro Max",
        "iPhone14,4" to "iPhone 13 mini", "iPhone14,5" to "iPhone 13", "iPhone14,2" to "iPhone 13 Pro",
        "iPhone14,3" to "iPhone 13 Pro Max", "iPhone14,6" to "iPhone SE (3rd gen)",
        "iPhone14,7" to "iPhone 14", "iPhone14,8" to "iPhone 14 Plus", "iPhone15,2" to "iPhone 14 Pro",
        "iPhone15,3" to "iPhone 14 Pro Max",
        "iPhone15,4" to "iPhone 15", "iPhone15,5" to "iPhone 15 Plus", "iPhone16,1" to "iPhone 15 Pro",
        "iPhone16,2" to "iPhone 15 Pro Max",
        "iPhone17,3" to "iPhone 16", "iPhone17,4" to "iPhone 16 Plus", "iPhone17,1" to "iPhone 16 Pro",
        "iPhone17,2" to "iPhone 16 Pro Max", "iPhone17,5" to "iPhone 16e",
        "iPhone18,3" to "iPhone 17", "iPhone18,1" to "iPhone 17 Pro", "iPhone18,2" to "iPhone 17 Pro Max",
        "iPhone18,4" to "iPhone Air",
    )

    fun modelName(identifier: String?): String? = models[identifier?.trim()]

    /** [name] as shown: kept unless generic and a session [peer] gave a better one; a coded name is decoded first. */
    fun label(name: String?, peer: PhonePeer?): String? {
        val readable = readable(name)
        return if (isGeneric(readable) && peer != null) iPhoneName(peer.name, peer.model) else readable
    }

    // Some phones' Bluetooth names reach the stereo as one long base64 run: a block of binary data with the
    // real name ("Sam's Pixel 9") at the end. Seen on a Pixel 11 Pro XL with an Alps MT8163 stereo.
    private val coded = Regex("[A-Za-z0-9_+/=-]{24,}")

    /** The readable name inside a coded Bluetooth name, else [name] unchanged. */
    fun readable(name: String?): String? {
        val raw = name?.trim() ?: return null
        if (!coded.matches(raw)) return name
        val bytes = base64(raw) ?: return name
        // The longest printable tail (UTF-8 text with at least two letters) is the name.
        var start = bytes.size
        while (start > 0 && printable(bytes[start - 1])) start--
        val tail = String(bytes, start, bytes.size - start, Charsets.UTF_8).trim()
        // Only when it clearly is binary data plus a name: a control byte before it, and a name with a space
        // in it ("Sam's Pixel 9"), so a long plain name that happens to be valid base64 is left alone.
        val binaryBefore = (0 until start).any { bytes[it].toInt() and 0xFF < 0x20 }
        return tail.takeIf { binaryBefore && it.length >= 5 && ' ' in it && it.count(Char::isLetter) >= 3 } ?: name
    }

    private fun printable(b: Byte): Boolean = b.toInt() and 0xFF >= 0x20 && b.toInt() != 0x7F

    /** Standard or URL-safe base64, padding optional; null if it is not base64 (no java.util.Base64 below API 26). */
    private fun base64(s: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var acc = 0
        var bits = 0
        for (c in s) {
            if (c == '=') break
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** The driver's own device name if it is not generic, else the model's name, else "iPhone". */
    fun iPhoneName(deviceName: String?, model: String?): String =
        deviceName?.trim()?.takeIf { !isGeneric(it) } ?: modelName(model) ?: "iPhone"
}
