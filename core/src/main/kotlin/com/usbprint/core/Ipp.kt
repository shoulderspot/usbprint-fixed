package com.usbprint.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** IPP (RFC 8010/8011) data model and binary codec. */
object IppTag {
    const val OPERATION = 0x01
    const val JOB = 0x02
    const val END = 0x03
    const val PRINTER = 0x04
    const val UNSUPPORTED = 0x05

    const val INTEGER = 0x21; const val BOOLEAN = 0x22; const val ENUM = 0x23
    const val OCTET = 0x30; const val DATETIME = 0x31; const val RESOLUTION = 0x32; const val RANGE = 0x33
    const val BEG_COLLECTION = 0x34; const val TEXT_LANG = 0x35; const val NAME_LANG = 0x36; const val END_COLLECTION = 0x37
    const val TEXT = 0x41; const val NAME = 0x42; const val KEYWORD = 0x44; const val URI = 0x45
    const val CHARSET = 0x47; const val LANGUAGE = 0x48; const val MIME = 0x49; const val MEMBER_NAME = 0x4A
}

object IppOp {
    const val PRINT_JOB = 0x0002; const val VALIDATE_JOB = 0x0004; const val CANCEL_JOB = 0x0008
    const val GET_JOB_ATTRIBUTES = 0x0009; const val GET_JOBS = 0x000A; const val GET_PRINTER_ATTRIBUTES = 0x000B
    const val HOLD_JOB = 0x000C; const val RELEASE_JOB = 0x000D; const val PURGE_JOBS = 0x0012
}

class IppValue private constructor(val tag: Int, val bytes: ByteArray, val members: List<Pair<String, List<IppValue>>>?) {
    fun int(): Int = ByteBuffer.wrap(bytes).int
    fun bool(): Boolean = bytes.isNotEmpty() && bytes[0].toInt() != 0
    fun str(): String = String(bytes, Charsets.UTF_8)
    fun range(): Pair<Int, Int> = ByteBuffer.wrap(bytes).let { it.int to it.int }
    /** (x, y, units) – units 3 = dots per inch. */
    fun resolution(): Triple<Int, Int, Int> = ByteBuffer.wrap(bytes).let { Triple(it.int, it.int, it.get().toInt()) }
    fun member(name: String): IppValue? = members?.firstOrNull { it.first == name }?.second?.firstOrNull()
    val isCollection get() = members != null
    override fun toString(): String = when {
        members != null -> members.joinToString(prefix = "{", postfix = "}") { "${it.first}=${it.second}" }
        tag == IppTag.INTEGER || tag == IppTag.ENUM -> int().toString()
        tag == IppTag.BOOLEAN -> bool().toString()
        tag == IppTag.RANGE -> range().toString()
        tag == IppTag.RESOLUTION -> resolution().toString()
        tag >= 0x40 -> str()
        else -> "bytes(${bytes.size})"
    }

    companion object {
        private fun i32(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
        fun int(v: Int) = IppValue(IppTag.INTEGER, i32(v), null)
        fun enum(v: Int) = IppValue(IppTag.ENUM, i32(v), null)
        fun bool(v: Boolean) = IppValue(IppTag.BOOLEAN, byteArrayOf(if (v) 1 else 0), null)
        private fun s(tag: Int, v: String) = IppValue(tag, v.toByteArray(Charsets.UTF_8), null)
        fun keyword(v: String) = s(IppTag.KEYWORD, v)
        fun text(v: String) = s(IppTag.TEXT, v)
        fun name(v: String) = s(IppTag.NAME, v)
        fun uri(v: String) = s(IppTag.URI, v)
        fun charset(v: String) = s(IppTag.CHARSET, v)
        fun language(v: String) = s(IppTag.LANGUAGE, v)
        fun mime(v: String) = s(IppTag.MIME, v)
        fun range(lo: Int, hi: Int) = IppValue(IppTag.RANGE, ByteBuffer.allocate(8).putInt(lo).putInt(hi).array(), null)
        fun resolution(x: Int, y: Int, units: Int = 3) = IppValue(IppTag.RESOLUTION, ByteBuffer.allocate(9).putInt(x).putInt(y).put(units.toByte()).array(), null)
        fun collection(vararg members: Pair<String, IppValue>) =
            IppValue(IppTag.BEG_COLLECTION, ByteArray(0), members.map { it.first to listOf(it.second) })
        fun collectionOf(members: List<Pair<String, List<IppValue>>>) = IppValue(IppTag.BEG_COLLECTION, ByteArray(0), members)
        internal fun raw(tag: Int, bytes: ByteArray) = IppValue(tag, bytes, null)
    }
}

class IppAttr(val name: String, val values: MutableList<IppValue>) {
    constructor(name: String, value: IppValue) : this(name, mutableListOf(value))
    val first: IppValue? get() = values.firstOrNull()
}

class IppGroup(val tag: Int, val attrs: MutableList<IppAttr> = mutableListOf()) {
    operator fun get(name: String): IppAttr? = attrs.firstOrNull { it.name == name }
    fun ints(name: String) = this[name]?.values?.map { it.int() } ?: emptyList()
    fun strings(name: String) = this[name]?.values?.map { it.str() } ?: emptyList()
    fun string(name: String) = this[name]?.first?.str()
    fun int(name: String) = this[name]?.first?.int()
    fun bool(name: String) = this[name]?.first?.bool()
}

class IppMessage(
    val code: Int, // operation id (request) or status code (response)
    val requestId: Int,
    val groups: List<IppGroup>,
    val versionMajor: Int = 2,
    val versionMinor: Int = 0
) {
    fun group(tag: Int): IppGroup? = groups.firstOrNull { it.tag == tag }
    fun groupsOf(tag: Int): List<IppGroup> = groups.filter { it.tag == tag }
    val isSuccess get() = code < 0x0100
}

class IppParseException(msg: String) : Exception(msg)
class IppException(val status: Int, message: String) : Exception("IPP error 0x${status.toString(16)}: $message")

object IppCodec {
    fun encode(msg: IppMessage): ByteArray {
        val bo = ByteArrayOutputStream()
        val o = DataOutputStream(bo)
        o.writeByte(msg.versionMajor); o.writeByte(msg.versionMinor)
        o.writeShort(msg.code); o.writeInt(msg.requestId)
        for (g in msg.groups) {
            o.writeByte(g.tag)
            for (a in g.attrs) a.values.forEachIndexed { i, v -> writeValue(o, if (i == 0) a.name else "", v) }
        }
        o.writeByte(IppTag.END)
        return bo.toByteArray()
    }

    private fun writeValue(o: DataOutputStream, name: String, v: IppValue) {
        val nb = name.toByteArray(Charsets.UTF_8)
        o.writeByte(v.tag); o.writeShort(nb.size); o.write(nb)
        if (v.members != null) {
            o.writeShort(0)
            for ((mn, mvs) in v.members) {
                val mb = mn.toByteArray(Charsets.UTF_8)
                o.writeByte(IppTag.MEMBER_NAME); o.writeShort(0); o.writeShort(mb.size); o.write(mb)
                for (mv in mvs) writeValue(o, "", mv)
            }
            o.writeByte(IppTag.END_COLLECTION); o.writeShort(0); o.writeShort(0)
        } else {
            o.writeShort(v.bytes.size); o.write(v.bytes)
        }
    }

    /** Decodes a message; bytes after the end-of-attributes tag (document data) are ignored. */
    fun decode(data: ByteArray): IppMessage = decodeWithLength(data).first

    /** Like [decode] but also returns how many bytes the IPP header used, so callers can find the document data. */
    fun decodeWithLength(data: ByteArray): Pair<IppMessage, Int> {
        val r = Reader(data)
        val vmaj = r.u8(); val vmin = r.u8(); val code = r.u16(); val reqId = r.i32()
        val groups = ArrayList<IppGroup>()
        var group: IppGroup? = null
        var last: IppAttr? = null
        while (true) {
            val t = r.u8()
            if (t == IppTag.END) break
            if (t <= 0x0F) { group = IppGroup(t).also { groups += it }; last = null; continue }
            val nameLen = r.u16()
            val name = r.str(nameLen)
            val value = r.value(t)
            if (nameLen == 0) {
                (last ?: throw IppParseException("Additional value without an attribute")).values += value
            } else {
                last = IppAttr(name, value)
                (group ?: throw IppParseException("Attribute outside a group")).attrs += last
            }
        }
        return IppMessage(code, reqId, groups, vmaj, vmin) to r.p
    }

    private class Reader(val d: ByteArray) {
        var p = 0
        fun need(n: Int) { if (n < 0 || p + n > d.size) throw IppParseException("Truncated IPP message") }
        fun u8(): Int { need(1); return d[p++].toInt() and 0xFF }
        fun u16(): Int { need(2); return (u8() shl 8) or u8() }
        fun i32(): Int { need(4); return (u16() shl 16) or u16() }
        fun bytes(n: Int): ByteArray { need(n); return d.copyOfRange(p, p + n).also { p += n } }
        fun str(n: Int) = String(bytes(n), Charsets.UTF_8)
        fun peek(): Int { need(1); return d[p].toInt() and 0xFF }

        /** Reads the length-prefixed value that follows a tag and name. */
        fun value(tag: Int): IppValue {
            val len = u16()
            if (tag != IppTag.BEG_COLLECTION) return IppValue.raw(tag, bytes(len))
            bytes(len)
            val members = ArrayList<Pair<String, List<IppValue>>>()
            while (true) {
                val t = u8()
                if (t == IppTag.END_COLLECTION) { bytes(u16()); bytes(u16()); break }
                if (t != IppTag.MEMBER_NAME) throw IppParseException("Bad collection member tag 0x${t.toString(16)}")
                bytes(u16())
                val memberName = str(u16())
                val vals = ArrayList<IppValue>()
                do {
                    val vt = u8()
                    bytes(u16()) // name length is always 0 inside collections
                    vals += value(vt)
                } while (peek() != IppTag.MEMBER_NAME && peek() != IppTag.END_COLLECTION)
                members += memberName to vals
            }
            return IppValue.collectionOf(members)
        }
    }
}
