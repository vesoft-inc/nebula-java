/* Copyright (c) 2026 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.data;

import com.google.protobuf.ByteString;
import com.vesoft.nebula.driver.graph.decode.ColumnType;
import com.vesoft.nebula.proto.common.Status;
import com.vesoft.nebula.proto.graph.ExecuteFinal;
import com.vesoft.nebula.proto.graph.NestedVector;
import com.vesoft.nebula.proto.graph.RowType;
import com.vesoft.nebula.proto.graph.StreamingExecuteResponse;
import com.vesoft.nebula.proto.graph.ValueType;
import com.vesoft.nebula.proto.graph.VectorBatch;
import com.vesoft.nebula.proto.graph.VectorCommonMetaData;
import com.vesoft.nebula.proto.graph.VectorTableMetaData;
import io.grpc.Context;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Assert;
import org.junit.Test;

public class StreamingResultSetTest {

    @Test
    public void testRowsAcrossBatchesAndFinalState() throws Exception {
        AtomicBoolean released = new AtomicBoolean(false);
        StreamingResultSet result = result(
                Arrays.asList(metadata(), batch(1, 2), batch(3), successFinal()), released);

        Assert.assertEquals(Collections.singletonList("x"), result.getColumnNames());
        Assert.assertEquals(Collections.singletonList(ColumnType.COLUMN_TYPE_INT64),
                            result.getColumnTypes());
        Assert.assertEquals(-1, result.rowSize());
        Assert.assertFalse(released.get());

        ResultSet.Record first = result.next();
        Assert.assertEquals(1L, first.get("x").asLong());
        Assert.assertEquals(2L, result.next().get(0).asLong());
        Assert.assertEquals(3L, result.next().get("x").asLong());
        Assert.assertFalse(result.hasNext());

        Assert.assertTrue(result.isSucceeded());
        Assert.assertNull(result.getError());
        Assert.assertTrue(released.get());
        // Records own decoded values and remain valid after their batch has been released.
        Assert.assertEquals(1L, first.get("x").asLong());
        result.close();
        Assert.assertNull(result.getError());
    }

    @Test
    public void testIncompleteStreamAndMalformedBatch() {
        AtomicBoolean released = new AtomicBoolean(false);
        StreamingResultSet incomplete = result(Collections.singletonList(metadata()), released);
        Assert.assertFalse(incomplete.hasNext());
        Assert.assertNotNull(incomplete.getError());
        Assert.assertTrue(released.get());

        StreamingExecuteResponse emptyBatch = StreamingExecuteResponse.newBuilder()
                .setBatch(VectorBatch.newBuilder().build())
                .build();
        StreamingResultSet malformed = result(
                Arrays.asList(metadata(), emptyBatch, successFinal()), new AtomicBoolean());
        Assert.assertFalse(malformed.hasNext());
        Assert.assertNotNull(malformed.getError());
        Assert.assertFalse(malformed.isSucceeded());
    }

    @Test
    public void testOnlyFinalAndServerError() {
        StreamingResultSet empty = result(
                Collections.singletonList(successFinal()), new AtomicBoolean());
        Assert.assertTrue(empty.isDone());
        Assert.assertTrue(empty.isSucceeded());
        Assert.assertFalse(empty.hasNext());
        Assert.assertTrue(empty.getColumnNames().isEmpty());

        StreamingExecuteResponse errorFinal = StreamingExecuteResponse.newBuilder()
                .setFinal(ExecuteFinal.newBuilder()
                        .setStatus(Status.newBuilder()
                                .setCode(ByteString.copyFromUtf8("42000"))
                                .setMessage(ByteString.copyFromUtf8("bad query"))))
                .build();
        StreamingResultSet failed = result(
                Collections.singletonList(errorFinal), new AtomicBoolean());
        Assert.assertNotNull(failed.getError());
        Assert.assertEquals("bad query", failed.getErrorMessage());
        Assert.assertFalse(failed.isSucceeded());
    }

    private StreamingResultSet result(List<StreamingExecuteResponse> responses,
                                      AtomicBoolean released) {
        Context.CancellableContext context = Context.current().withCancellation();
        StreamingResultSet result = new StreamingResultSet(
                responses.iterator(), context, () -> released.set(true));
        result.initialize();
        return result;
    }

    public static StreamingExecuteResponse metadata() {
        VectorTableMetaData metadata = VectorTableMetaData.newBuilder()
                .setIsLittleEndian(true)
                .setRowType(RowType.newBuilder()
                        .setNumColumns(1)
                        .addColumnNames("x")
                        .addColumnTypes(ValueType.newBuilder()
                                .setValueType(ByteString.copyFrom(new byte[]{0x0b}))))
                .build();
        return StreamingExecuteResponse.newBuilder().setMetadata(metadata).build();
    }

    public static StreamingExecuteResponse batch(long... values) {
        ByteBuffer data = ByteBuffer.allocate(values.length * Long.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        for (long value : values) {
            data.putLong(value);
        }
        NestedVector vector = NestedVector.newBuilder()
                .setCommonMetaData(VectorCommonMetaData.newBuilder()
                        .setNumRecords(values.length)
                        .setVectorContentType(0x102))
                .setVectorData(ByteString.copyFrom(data.array()))
                .build();
        return StreamingExecuteResponse.newBuilder()
                .setBatch(VectorBatch.newBuilder().addVectors(vector))
                .build();
    }

    public static StreamingExecuteResponse successFinal() {
        return StreamingExecuteResponse.newBuilder()
                .setFinal(ExecuteFinal.newBuilder()
                        .setStatus(Status.newBuilder()
                                .setCode(ByteString.copyFromUtf8("00000")))
                        .setCursor(ByteString.copyFromUtf8("cursor")))
                .build();
    }
}
