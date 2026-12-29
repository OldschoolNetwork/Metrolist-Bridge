package com.metrolist.shared.deviceconnect

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One explicitly requested transfer. No session credentials in discovery, URI or QR data. */
object BridgeProfile {
    const val MAX = 96 * 1024 * 1024
    private const val PORT = 45389
    private const val MAGIC = 0x4D424731
    private val random = SecureRandom()
    private const val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    fun newCode() = List(16) { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    fun normalize(code: String) = code.replace(" ", "").replace("-", "").uppercase()

    private fun cipher(mode: Int, password: String, salt: ByteArray, nonce: ByteArray): Cipher {
        require(password.length in 12..128)
        val spec = PBEKeySpec(password.toCharArray(), salt, 600000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            }
        } finally { key.fill(0) }
    }

    fun seal(profile: File, password: String): ByteArray {
        require(profile.length() in 1L..(MAX - 64).toLong())
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val input = profile.readBytes()
        val encrypted = try { cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(input) }
            finally { input.fill(0) }
        return java.nio.ByteBuffer.allocate(32 + encrypted.size).putInt(MAGIC).put(salt).put(iv).put(encrypted).array()
    }

    fun unseal(data: ByteArray, password: String, destination: File) {
        require(data.size in 49..MAX)
        val buffer = java.nio.ByteBuffer.wrap(data)
        require(buffer.int == MAGIC)
        val salt = ByteArray(16).also { buffer.get(it) }
        val iv = ByteArray(12).also { buffer.get(it) }
        val plain = cipher(Cipher.DECRYPT_MODE, password, salt, iv).doFinal(data, 32, data.size - 32)
        try { destination.writeBytes(plain) } finally { plain.fill(0) }
    }

    fun load(input: InputStream): ByteArray = input.use {
        val out = java.io.ByteArrayOutputStream()
        val block = ByteArray(65536)
        while (true) {
            val size = it.read(block)
            if (size < 0) break
            check(out.size() + size <= MAX)
            out.write(block, 0, size)
        }
        out.toByteArray()
    }

    private fun local(host: String): InetAddress {
        require(host.matches(Regex("[0-9.]{7,15}")))
        return InetAddress.getByName(host).also { require(it.isSiteLocalAddress && it.hostAddress == host) }
    }

    fun send(peer: String, encrypted: ByteArray) {
        Socket(java.net.Proxy.NO_PROXY).use { socket ->
            socket.soTimeout = 30000
            socket.connect(InetSocketAddress(local(peer), PORT), 6000)
            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(MAGIC)
                writeInt(encrypted.size)
                write(encrypted)
                flush()
            }
            check(DataInputStream(socket.getInputStream()).readInt() == MAGIC)
        }
    }

    suspend fun receive(
        address: String, code: String, destination: File,
        onReady: suspend () -> Unit = {},
        cancelled: () -> Boolean = { false },
        onReceiving: suspend () -> Unit = {},
    ) {
        ServerSocket().use { listener ->
            listener.reuseAddress = true
            listener.bind(InetSocketAddress(local(address), PORT), 1)
            listener.soTimeout = 500
            onReady()
            val end = System.nanoTime() + 180_000_000_000L
            while (System.nanoTime() < end) {
                currentCoroutineContext().ensureActive()
                if (cancelled()) return
                val socket = try { listener.accept() } catch (_: java.net.SocketTimeoutException) { continue }
                socket.use {
                    require(it.inetAddress.isSiteLocalAddress)
                    it.soTimeout = 15000
                    val input = DataInputStream(it.getInputStream())
                    require(input.readInt() == MAGIC)
                    val length = input.readInt()
                    require(length in 49..MAX)
                    onReceiving()
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    currentCoroutineContext().ensureActive()
                    unseal(bytes, code, destination)
                    DataOutputStream(it.getOutputStream()).apply { writeInt(MAGIC); flush() }
                }
                return
            }
            error("expired")
        }
    }
}
