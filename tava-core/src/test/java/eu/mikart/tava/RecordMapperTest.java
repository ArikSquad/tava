package eu.mikart.tava;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.schema.GeneratedValue;
import eu.mikart.tava.schema.annotation.Generated;
import eu.mikart.tava.schema.annotation.Identity;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RecordMapperTest {
    record PrimitiveLongIdentity(
            @Identity @Generated(GeneratedValue.IDENTITY) long id, String name) {}

    record PrimitiveIntIdentity(
            @Identity @Generated(GeneratedValue.IDENTITY) int id, String name) {}

    record PrimitiveShortIdentity(
            @Identity @Generated(GeneratedValue.IDENTITY) short id, String name) {}

    record PrimitiveNonGeneratedIdentity(@Identity long id, String name) {}

    record BoxedIdentity(
            @Identity @Generated(GeneratedValue.IDENTITY) Long id, String name) {}

    record GeneratedUuidAndNow(
            @Identity @Generated(GeneratedValue.UUID) UUID id,
            @Generated(GeneratedValue.NOW) Instant createdAt,
            String name) {}

    @Test
    void omitsZeroPrimitiveGeneratedIdentityButPreservesNonZeroAndNonGenerated() {
        EntityRecord zeroLong =
                RecordMapper.of(PrimitiveLongIdentity.class).write(new PrimitiveLongIdentity(0L, "Ada"));
        assertFalse(zeroLong.values().containsKey("id"));
        assertEquals("Ada", zeroLong.get("name"));

        EntityRecord explicitLong =
                RecordMapper.of(PrimitiveLongIdentity.class).write(new PrimitiveLongIdentity(42L, "Ada"));
        assertEquals(42L, explicitLong.get("id"));

        EntityRecord zeroInt = RecordMapper.of(PrimitiveIntIdentity.class).write(new PrimitiveIntIdentity(0, "Ada"));
        assertFalse(zeroInt.values().containsKey("id"));

        EntityRecord explicitInt =
                RecordMapper.of(PrimitiveIntIdentity.class).write(new PrimitiveIntIdentity(7, "Ada"));
        assertEquals(7, explicitInt.get("id"));

        EntityRecord zeroShort =
                RecordMapper.of(PrimitiveShortIdentity.class).write(new PrimitiveShortIdentity((short) 0, "Ada"));
        assertFalse(zeroShort.values().containsKey("id"));

        EntityRecord nonGenerated = RecordMapper.of(PrimitiveNonGeneratedIdentity.class)
                .write(new PrimitiveNonGeneratedIdentity(0L, "Ada"));
        assertEquals(0L, nonGenerated.get("id"));
    }

    @Test
    void boxedGeneratedIdentityOmitsOnlyNullAndPreservesUuidNowBehavior() {
        EntityRecord nullBoxed = RecordMapper.of(BoxedIdentity.class).write(new BoxedIdentity(null, "Ada"));
        assertFalse(nullBoxed.values().containsKey("id"));

        EntityRecord zeroBoxed = RecordMapper.of(BoxedIdentity.class).write(new BoxedIdentity(0L, "Ada"));
        assertEquals(0L, zeroBoxed.get("id"));

        EntityRecord uuidAndNow =
                RecordMapper.of(GeneratedUuidAndNow.class).write(new GeneratedUuidAndNow(null, null, "Ada"));
        assertInstanceOf(UUID.class, uuidAndNow.get("id"));
        assertFalse(uuidAndNow.values().containsKey("createdAt"));
    }
}
