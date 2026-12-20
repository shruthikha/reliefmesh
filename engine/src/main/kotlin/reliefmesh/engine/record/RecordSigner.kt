package reliefmesh.engine.record

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.crdt.OrSet
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.Signature

/**
 * Signs and checks the writes inside one record (ADR-008).
 *
 * Each signature covers a *claim*: the record type and id, the field number,
 * the kind of write, the value and the timestamp. Binding all of these means a
 * valid signature cannot be moved to another record, another field or another
 * value: it is only valid exactly where it was made.
 *
 * Who must have signed? The phone named in the write's timestamp: the edit
 * timestamp for a set, the tag for an add, the remove time for a remove, and
 * the creation timestamp (the record id) for the header.
 */
internal class RecordSigner(private val recordType: String, private val id: RecordId) {

    // ---- making signed writes ----------------------------------------------

    fun signHeader(by: Author): Signature = by.identity.sign(headerClaim())

    fun <T> signedRegister(by: Author, field: Int, serializer: KSerializer<T>, value: T, at: HlcTimestamp) =
        LwwRegister(value, at, by.identity.sign(setClaim(field, serializer, value, at)))

    fun <T> set(by: Author, field: Int, serializer: KSerializer<T>, register: LwwRegister<T>, value: T) =
        register.set(value, by.clock) { at -> by.identity.sign(setClaim(field, serializer, value, at)) }

    fun <E : Comparable<E>> add(by: Author, field: Int, serializer: KSerializer<E>, set: OrSet<E>, element: E) =
        set.add(element, by.clock) { tag -> by.identity.sign(addClaim(field, serializer, element, tag)) }

    fun <E : Comparable<E>> remove(by: Author, field: Int, set: OrSet<E>, element: E) =
        set.remove(element, by.clock) { tag, at -> by.identity.sign(removeClaim(field, tag, at)) }

    // ---- checking ------------------------------------------------------------

    fun headerValid(keys: KeyRing, signature: Signature): Boolean =
        keys.verify(id.creator, headerClaim(), signature)

    fun <T> valid(keys: KeyRing, field: Int, serializer: KSerializer<T>, register: LwwRegister<T>): Boolean =
        keys.verify(
            register.timestamp.nodeId,
            setClaim(field, serializer, register.value, register.timestamp),
            register.signature,
        )

    fun <E : Comparable<E>> valid(keys: KeyRing, field: Int, serializer: KSerializer<E>, set: OrSet<E>): Boolean =
        set.liveAdds.all { keys.verify(it.tag.nodeId, addClaim(field, serializer, it.element, it.tag), it.signature) } &&
            set.tombstones.all { keys.verify(it.removedAt.nodeId, removeClaim(field, it.tag, it.removedAt), it.signature) }

    // ---- the exact bytes that get signed ------------------------------------

    private fun headerClaim(): ByteArray =
        ProtoBuf.encodeToByteArray(HeaderClaim.serializer(), HeaderClaim("header", recordType, id))

    private fun <T> setClaim(field: Int, serializer: KSerializer<T>, value: T, at: HlcTimestamp): ByteArray =
        ProtoBuf.encodeToByteArray(ValueClaim.serializer(serializer), ValueClaim("set", recordType, id, field, value, at))

    private fun <E> addClaim(field: Int, serializer: KSerializer<E>, element: E, tag: HlcTimestamp): ByteArray =
        ProtoBuf.encodeToByteArray(ValueClaim.serializer(serializer), ValueClaim("add", recordType, id, field, element, tag))

    private fun removeClaim(field: Int, tag: HlcTimestamp, at: HlcTimestamp): ByteArray =
        ProtoBuf.encodeToByteArray(RemoveClaim.serializer(), RemoveClaim("remove", recordType, id, field, tag, at))
}

/*
 * Claims are never stored or sent: they are rebuilt from the record when
 * signing and checking. The "kind" string comes first so a claim of one kind
 * can never be mistaken for another.
 */

@Serializable
private class HeaderClaim(
    @ProtoNumber(1) val kind: String,
    @ProtoNumber(2) val recordType: String,
    @ProtoNumber(3) val recordId: RecordId,
)

@Serializable
private class ValueClaim<T>(
    @ProtoNumber(1) val kind: String,
    @ProtoNumber(2) val recordType: String,
    @ProtoNumber(3) val recordId: RecordId,
    @ProtoNumber(4) val field: Int,
    @ProtoNumber(5) val value: T,
    @ProtoNumber(6) val timestamp: HlcTimestamp,
)

@Serializable
private class RemoveClaim(
    @ProtoNumber(1) val kind: String,
    @ProtoNumber(2) val recordType: String,
    @ProtoNumber(3) val recordId: RecordId,
    @ProtoNumber(4) val field: Int,
    @ProtoNumber(5) val tag: HlcTimestamp,
    @ProtoNumber(6) val removedAt: HlcTimestamp,
)
