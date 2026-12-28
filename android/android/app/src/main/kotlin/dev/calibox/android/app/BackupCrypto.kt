package dev.calibox.android.app

import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.LinkedHashSet
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM RFC 8439 ChaCha20-Poly1305 AEAD, PBKDF2-HMAC-SHA256, and WebDAV snapshot parser.
 * Byte-for-byte compatible with Calibox Desktop's `src-tauri/src/backup.rs` on Android API 26+
 * and standalone JVM regression tests without external crypto dependencies.
 */
internal object BackupCrypto {
    const val FORMAT_V2: String = "calibox-backup"
    const val FORMAT_ENCRYPTED: String = "calibox-backup-encrypted"
    const val VERSION_V2: Int = 2
    const val KDF_PBKDF2: String = "pbkdf2-hmac-sha256"
    const val CIPHER_CHACHA20: String = "chacha20-poly1305"
    const val DEFAULT_ITERATIONS: Int = 210_000
    const val MAX_WEBDAV_SNAPSHOTS: Int = 5
    const val MAX_BACKUP_BYTES: Int = 64 * 1024 * 1024

    val AAD_V2: ByteArray = "calibox-backup-encrypted:v2".toByteArray(StandardCharsets.UTF_8)
    private val P_1305: BigInteger = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5))
    private val MASK_128: BigInteger = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)

    data class WebDavSnapshot(
        val fileName: String,
        val modifiedAt: String?,
        val size: Long?,
        val encrypted: Boolean,
        val isLatest: Boolean
    )

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        val sb = StringBuilder(64)
        for (b in digest) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    private val HEX = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val secretKey = if (key.isEmpty()) {
            SecretKeySpec(ByteArray(32), "HmacSHA256")
        } else {
            SecretKeySpec(key, "HmacSHA256")
        }
        mac.init(secretKey)
        return mac.doFinal(data)
    }

    @Throws(IOException::class)
    fun pbkdf2HmacSha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        if (iterations < 10_000 || iterations > 5_000_000) {
            throw IOException("Unsupported backup KDF iteration count")
        }
        val mac = Mac.getInstance("HmacSHA256")
        val keySpec = if (password.isEmpty()) {
            SecretKeySpec(ByteArray(32), "HmacSHA256")
        } else {
            SecretKeySpec(password, "HmacSHA256")
        }
        mac.init(keySpec)
        val saltBlock = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, saltBlock, 0, salt.size)
        saltBlock[salt.size] = 0
        saltBlock[salt.size + 1] = 0
        saltBlock[salt.size + 2] = 0
        saltBlock[salt.size + 3] = 1

        var u = mac.doFinal(saltBlock)
        val t = u.copyOf()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in 0 until 32) {
                t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
        }
        return t
    }

    private fun rotl32(v: Int, n: Int): Int = (v shl n) or (v ushr (32 - n))

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = rotl32(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = rotl32(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = rotl32(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = rotl32(s[b] xor s[c], 7)
    }

    private fun le32(buf: ByteArray, off: Int): Int {
        return (buf[off].toInt() and 0xff) or
            ((buf[off + 1].toInt() and 0xff) shl 8) or
            ((buf[off + 2].toInt() and 0xff) shl 16) or
            ((buf[off + 3].toInt() and 0xff) shl 24)
    }

    private fun putLe32(out: ByteArray, off: Int, v: Int) {
        out[off] = (v and 0xff).toByte()
        out[off + 1] = ((v ushr 8) and 0xff).toByte()
        out[off + 2] = ((v ushr 16) and 0xff).toByte()
        out[off + 3] = ((v ushr 24) and 0xff).toByte()
    }

    fun chacha20Block(key: ByteArray, counter: Int, nonce: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        val state = IntArray(16)
        state[0] = 0x61707865
        state[1] = 0x3320646e
        state[2] = 0x79622d32
        state[3] = 0x6b206574
        for (i in 0 until 8) state[4 + i] = le32(key, i * 4)
        state[12] = counter
        for (i in 0 until 3) state[13 + i] = le32(nonce, i * 4)

        val w = state.copyOf()
        for (round in 0 until 10) {
            quarterRound(w, 0, 4, 8, 12)
            quarterRound(w, 1, 5, 9, 13)
            quarterRound(w, 2, 6, 10, 14)
            quarterRound(w, 3, 7, 11, 15)
            quarterRound(w, 0, 5, 10, 15)
            quarterRound(w, 1, 6, 11, 12)
            quarterRound(w, 2, 7, 8, 13)
            quarterRound(w, 3, 4, 9, 14)
        }

        val out = ByteArray(64)
        for (i in 0 until 16) {
            putLe32(out, i * 4, w[i] + state[i])
        }
        return out
    }

    private fun chacha20Xor(key: ByteArray, initialCounter: Int, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var offset = 0
        var blockIdx = 0
        while (offset < data.size) {
            val block = chacha20Block(key, initialCounter + blockIdx, nonce)
            val take = minOf(64, data.size - offset)
            for (j in 0 until take) {
                out[offset + j] = (data[offset + j].toInt() xor block[j].toInt()).toByte()
            }
            offset += take
            blockIdx++
        }
        return out
    }

    private fun leBytesToUnsignedBigInt(leBytes: ByteArray): BigInteger {
        val be = ByteArray(leBytes.size + 1)
        for (i in leBytes.indices) {
            be[be.size - 1 - i] = leBytes[i]
        }
        return BigInteger(be)
    }

    fun poly1305Mac(key: ByteArray, msg: ByteArray): ByteArray {
        require(key.size == 32)
        val rBytes = key.copyOfRange(0, 16)
        rBytes[3] = (rBytes[3].toInt() and 15).toByte()
        rBytes[7] = (rBytes[7].toInt() and 15).toByte()
        rBytes[11] = (rBytes[11].toInt() and 15).toByte()
        rBytes[15] = (rBytes[15].toInt() and 15).toByte()
        rBytes[4] = (rBytes[4].toInt() and 252).toByte()
        rBytes[8] = (rBytes[8].toInt() and 252).toByte()
        rBytes[12] = (rBytes[12].toInt() and 252).toByte()

        val r = leBytesToUnsignedBigInt(rBytes)
        val s = leBytesToUnsignedBigInt(key.copyOfRange(16, 32))
        var acc = BigInteger.ZERO

        var offset = 0
        while (offset < msg.size) {
            val len = minOf(16, msg.size - offset)
            val chunk = ByteArray(len + 1)
            System.arraycopy(msg, offset, chunk, 0, len)
            chunk[len] = 1
            val n = leBytesToUnsignedBigInt(chunk)
            acc = acc.add(n).multiply(r).mod(P_1305)
            offset += len
        }
        val tagNum = acc.add(s).and(MASK_128)
        val be = tagNum.toByteArray()
        val tag = ByteArray(16)
        for (i in 0 until 16) {
            val beIdx = be.size - 1 - i
            tag[i] = if (beIdx >= 0) be[beIdx] else 0
        }
        return tag
    }

    private fun buildPoly1305Input(aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val aadPad = (16 - (aad.size % 16)) % 16
        val ctPad = (16 - (ciphertext.size % 16)) % 16
        val buf = ByteBuffer.allocate(aad.size + aadPad + ciphertext.size + ctPad + 16)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(aad)
        if (aadPad > 0) buf.put(ByteArray(aadPad))
        buf.put(ciphertext)
        if (ctPad > 0) buf.put(ByteArray(ctPad))
        buf.putLong(aad.size.toLong())
        buf.putLong(ciphertext.size.toLong())
        return buf.array()
    }

    fun aeadEncrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val otk = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val ct = chacha20Xor(key, 1, nonce, plaintext)
        val tag = poly1305Mac(otk, buildPoly1305Input(aad, ct))
        val out = ByteArray(ct.size + 16)
        System.arraycopy(ct, 0, out, 0, ct.size)
        System.arraycopy(tag, 0, out, ct.size, 16)
        return out
    }

    @Throws(IOException::class)
    fun aeadDecrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertextAndTag: ByteArray): ByteArray {
        if (ciphertextAndTag.size < 16) throw IOException("Encrypted backup payload is truncated")
        val ctLen = ciphertextAndTag.size - 16
        val ct = ciphertextAndTag.copyOfRange(0, ctLen)
        val expectedTag = ciphertextAndTag.copyOfRange(ctLen, ciphertextAndTag.size)
        val otk = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val actualTag = poly1305Mac(otk, buildPoly1305Input(aad, ct))
        var diff = 0
        for (i in 0 until 16) {
            diff = diff or (actualTag[i].toInt() xor expectedTag[i].toInt())
        }
        if (diff != 0) {
            throw IOException("Incorrect backup password or corrupted backup")
        }
        return chacha20Xor(key, 1, nonce, ct)
    }

    @Throws(IOException::class)
    fun encryptPayload(
        plaintextJson: ByteArray,
        password: String,
        salt: ByteArray? = null,
        nonce: ByteArray? = null,
        iterations: Int = DEFAULT_ITERATIONS
    ): ByteArray {
        val rng = SecureRandom()
        val actualSalt = salt ?: ByteArray(16).also { rng.nextBytes(it) }
        val actualNonce = nonce ?: ByteArray(12).also { rng.nextBytes(it) }
        val key = pbkdf2HmacSha256(password.toByteArray(StandardCharsets.UTF_8), actualSalt, iterations)
        val ct = aeadEncrypt(key, actualNonce, AAD_V2, plaintextJson)
        val b64 = Base64.getEncoder()
        val env = JSONObject()
            .put("format", FORMAT_ENCRYPTED)
            .put("version", VERSION_V2)
            .put("kdf", KDF_PBKDF2)
            .put("iterations", iterations)
            .put("cipher", CIPHER_CHACHA20)
            .put("salt", b64.encodeToString(actualSalt))
            .put("nonce", b64.encodeToString(actualNonce))
            .put("ciphertext", b64.encodeToString(ct))
        return env.toString(2).toByteArray(StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    fun decryptEnvelope(root: JSONObject, password: String?): ByteArray {
        val pwd = password?.trim().orEmpty()
        if (pwd.isEmpty()) {
            throw IOException("Backup is encrypted; enter the backup password")
        }
        if (root.optInt("version", 0) > VERSION_V2) {
            throw IOException("Backup is from a newer Calibox")
        }
        val kdf = root.optString("kdf", "")
        val cipher = root.optString("cipher", "")
        if (kdf != KDF_PBKDF2 || cipher != CIPHER_CHACHA20) {
            throw IOException("Unsupported backup encryption: $kdf / $cipher")
        }
        val iterations = root.optInt("iterations", DEFAULT_ITERATIONS)
        val b64 = Base64.getDecoder()
        val salt: ByteArray
        val nonce: ByteArray
        val ct: ByteArray
        try {
            salt = b64.decode(root.optString("salt", "").trim())
            nonce = b64.decode(root.optString("nonce", "").trim())
            ct = b64.decode(root.optString("ciphertext", "").trim())
        } catch (e: IllegalArgumentException) {
            throw IOException("Corrupted base64 in encrypted backup", e)
        }
        if (nonce.size != 12) throw IOException("Invalid encrypted backup nonce")
        if (ct.size > MAX_BACKUP_BYTES) throw IOException("Backup too large")
        val key = pbkdf2HmacSha256(pwd.toByteArray(StandardCharsets.UTF_8), salt, iterations)
        return aeadDecrypt(key, nonce, AAD_V2, ct)
    }

    fun snapshotFilename(encrypted: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val stamp = fmt.format(Date(nowMs))
        return if (encrypted) "calibox-backup-$stamp.enc.json" else "calibox-backup-$stamp.v2.json"
    }

    fun isSnapshotFilename(name: String): Boolean {
        return name.startsWith("calibox-backup-") &&
            (name.endsWith(".v2.json") || name.endsWith(".enc.json")) &&
            !name.contains('/') && !name.contains('\\') && !name.contains("..")
    }

    private fun extractXmlTag(block: String, localName: String): String? {
        val re = Regex(
            "<(?:[A-Za-z0-9_-]+:)?$localName(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[A-Za-z0-9_-]+:)?$localName>",
            RegexOption.IGNORE_CASE
        )
        return re.find(block)?.groupValues?.get(1)?.trim()
    }

    fun parseWebdavPropfindSnapshots(xml: String, primaryFileName: String): List<WebDavSnapshot> {
        val respRe = Regex(
            "<(?:[A-Za-z0-9_-]+:)?response(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[A-Za-z0-9_-]+:)?response>",
            RegexOption.IGNORE_CASE
        )
        val seen = LinkedHashSet<String>()
        val list = ArrayList<WebDavSnapshot>()
        for (match in respRe.findAll(xml)) {
            val block = match.groupValues[1]
            val href = extractXmlTag(block, "href")?.trim()?.trimEnd('/') ?: continue
            if (href.isEmpty()) continue
            val rawBase = href.substringAfterLast('/').substringBefore('?')
            val fileName = try {
                java.net.URLDecoder.decode(rawBase.replace("+", "%2B"), "UTF-8")
            } catch (_: Exception) {
                rawBase
            }
            val isLatest = fileName == primaryFileName
            val isLegacyZip = fileName == "calibox-android-backup.zip"
            if (!isLatest && !isLegacyZip && !isSnapshotFilename(fileName)) continue
            if (!seen.add(fileName)) continue
            val modified = extractXmlTag(block, "getlastmodified")
            val size = extractXmlTag(block, "getcontentlength")?.toLongOrNull()
            list.add(
                WebDavSnapshot(
                    fileName = fileName,
                    modifiedAt = modified,
                    size = size,
                    encrypted = fileName.endsWith(".enc.json"),
                    isLatest = isLatest
                )
            )
        }
        list.sortWith(
            Comparator { a, b ->
                if (a.isLatest != b.isLatest) {
                    if (a.isLatest) -1 else 1
                } else {
                    b.fileName.compareTo(a.fileName)
                }
            }
        )
        return list
    }

    fun snapshotsToPrune(items: List<WebDavSnapshot>, keep: Int = MAX_WEBDAV_SNAPSHOTS): List<String> {
        return items
            .filter { !it.isLatest && isSnapshotFilename(it.fileName) }
            .map { it.fileName }
            .sortedDescending()
            .drop(keep)
    }
}
