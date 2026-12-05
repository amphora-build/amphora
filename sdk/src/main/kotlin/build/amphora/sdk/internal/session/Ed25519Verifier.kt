package build.amphora.sdk.internal.session

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier.
 *
 * Android's JCA only ships `Ed25519` from API 33, while `minSdk` is 31, so verification is done here
 * with [BigInteger] arithmetic and `SHA-512` (available on every API level and on the JVM). It only
 * verifies public data, so constant-time execution is not required.
 *
 * Strict checks beyond RFC 8032 §5.1.7: rejects non-canonical point encodings (`y >= p`, `-0`),
 * points off the curve, small-order public keys and `R` values, and non-canonical `S >= L`.
 * The group equation is checked cofactorless (`[S]B == R + [k]A`).
 */
internal object Ed25519Verifier {
    const val PUBLIC_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger =
        BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger =
        BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val SQRT_EXP: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)

    /** Extended homogeneous coordinates: x = X/Z, y = Y/Z, x*y = T/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE: Point =
        requireNotNull(decode(ByteArray(PUBLIC_KEY_BYTES) { 0x66 }.also { it[0] = 0x58 })) // y = 4/5

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        val a = decode(publicKey) ?: return false
        if (isSmallOrder(a)) return false
        val rBytes = signature.copyOfRange(0, 32)
        val r = decode(rBytes) ?: return false
        if (isSmallOrder(r)) return false
        val s = littleEndian(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val k =
            MessageDigest.getInstance("SHA-512").run {
                update(rBytes)
                update(publicKey)
                update(message)
                littleEndian(digest()).mod(L)
            }
        return equal(multiply(BASE, s), add(r, multiply(a, k)))
    }

    private fun littleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    /** RFC 8032 §5.1.3, rejecting non-canonical `y` and the `x = 0, sign = 1` encoding. */
    private fun decode(bytes: ByteArray): Point? {
        if (bytes.size != PUBLIC_KEY_BYTES) return null
        val raw = bytes.copyOf()
        val sign = (raw[31].toInt() ushr 7) and 1
        raw[31] = (raw[31].toInt() and 0x7F).toByte()
        val y = littleEndian(raw)
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val v3 = v.multiply(v).multiply(v).mod(P)
        val v7 = v3.multiply(v3).multiply(v).mod(P)
        var x = u.multiply(v3).multiply(u.multiply(v7).mod(P).modPow(SQRT_EXP, P)).mod(P)
        val vx2 = v.multiply(x).multiply(x).mod(P)
        x =
            when (vx2) {
                u -> x
                u.negate().mod(P) -> x.multiply(SQRT_M1).mod(P)
                else -> return null
            }
        if (x.signum() == 0 && sign == 1) return null
        if (x.testBit(0) != (sign == 1)) x = P.subtract(x)
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    /** RFC 8032 §5.1.4 complete addition for a = -1 twisted Edwards curves (also used for doubling). */
    private fun add(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = p.t.multiply(D2).multiply(q.t).mod(P)
        val d = p.z.shiftLeft(1).multiply(q.z).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun multiply(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        for (i in scalar.bitLength() - 1 downTo 0) {
            result = add(result, result)
            if (scalar.testBit(i)) result = add(result, point)
        }
        return result
    }

    private fun equal(p: Point, q: Point): Boolean =
        p.x.multiply(q.z).subtract(q.x.multiply(p.z)).mod(P).signum() == 0 &&
            p.y.multiply(q.z).subtract(q.y.multiply(p.z)).mod(P).signum() == 0

    /** True when `[8]P` is the identity, i.e. P lies in the torsion subgroup. */
    private fun isSmallOrder(point: Point): Boolean = equal(multiply(point, BigInteger.valueOf(8)), IDENTITY)
}
