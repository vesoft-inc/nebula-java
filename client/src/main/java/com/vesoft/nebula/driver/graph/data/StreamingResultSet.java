/* Copyright (c) 2026 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.data;

import com.google.common.base.Charsets;
import com.google.protobuf.ByteString;
import com.vesoft.nebula.driver.graph.ErrorCode;
import com.vesoft.nebula.driver.graph.decode.ColumnType;
import com.vesoft.nebula.driver.graph.decode.ResultSchema;
import com.vesoft.nebula.driver.graph.decode.ResultTable;
import com.vesoft.nebula.driver.graph.decode.Row;
import com.vesoft.nebula.proto.common.Status;
import com.vesoft.nebula.proto.graph.QueryStats;
import com.vesoft.nebula.proto.graph.StreamingExecuteResponse;
import com.vesoft.nebula.proto.graph.Summary;
import com.vesoft.nebula.proto.graph.VectorBatch;
import com.vesoft.nebula.proto.graph.VectorTableMetaData;
import io.grpc.Context;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Forward-only streaming query result.
 *
 * <p>One thread owns row iteration and metadata access. {@link #close()} may be called from
 * another thread to interrupt a blocked receive. Always inspect {@link #getError()} after the
 * iteration ends.</p>
 */
public final class StreamingResultSet
        implements Iterator<ResultSet.Record>, Iterable<ResultSet.Record>, AutoCloseable {

    private final Object                             stateLock = new Object();
    private final Iterator<StreamingExecuteResponse> responses;
    private final Context.CancellableContext         context;
    private final Runnable                           release;
    private final AtomicBoolean                      released = new AtomicBoolean(false);
    private final AtomicBoolean                      done     = new AtomicBoolean(false);
    private final AtomicBoolean                      closed   = new AtomicBoolean(false);

    private ResultSchema schema;
    private ResultTable  currentTable;

    private volatile Throwable error;
    private volatile Status    finalStatus;
    private volatile Summary   summary;
    private volatile ByteString cursor = ByteString.EMPTY;

    public StreamingResultSet(Iterator<StreamingExecuteResponse> responses,
                              Context.CancellableContext context,
                              Runnable release) {
        if (responses == null || context == null || release == null) {
            throw new IllegalArgumentException("stream, context, and release must not be null");
        }
        this.responses = responses;
        this.context = context;
        this.release = release;
    }

    /** Read the first response so callers know the stream was accepted by the server. */
    public void initialize() {
        readResponse();
    }

    @Override
    public boolean hasNext() {
        while (!done.get() && !closed.get()) {
            if (currentTable != null && currentTable.hasNext()) {
                return true;
            }
            currentTable = null;
            if (!readResponse()) {
                return false;
            }
        }
        return false;
    }

    @Override
    public ResultSet.Record next() {
        if (!hasNext()) {
            if (error != null) {
                throw new IllegalStateException("streaming query did not complete", error);
            }
            throw new NoSuchElementException("no more row record data");
        }
        try {
            Row row = currentTable.next();
            return new ResultSet.Record(schema.getColumnNames(), row);
        } catch (RuntimeException e) {
            fail(e);
            throw e;
        }
    }

    @Override
    public Iterator<ResultSet.Record> iterator() {
        return this;
    }

    /** Streaming results do not know their total row count up front. */
    public long rowSize() {
        return -1;
    }

    public List<String> getColumnNames() {
        readUntilMetadata();
        return schema == null ? Collections.emptyList() : schema.getColumnNames();
    }

    public List<ColumnType> getColumnTypes() {
        readUntilMetadata();
        return schema == null ? Collections.emptyList() : schema.getColumnTypes();
    }

    /** True only after the final response and a normal end of the RPC. */
    public boolean isSucceeded() {
        return done.get() && error == null && finalStatus != null
                && ErrorCode.SUCCESSFUL_COMPLETION.code.equals(
                        finalStatus.getCode().toString(Charsets.UTF_8));
    }

    public ErrorCode getErrorCode() {
        return finalStatus == null ? null
                : ErrorCode.find(finalStatus.getCode().toString(Charsets.UTF_8));
    }

    public String getErrorMessage() {
        if (finalStatus != null && !finalStatus.getMessage().isEmpty()) {
            return finalStatus.getMessage().toString(Charsets.UTF_8);
        }
        return error == null ? "" : error.getMessage();
    }

    /** Transport, protocol, server-status, decode, or cancellation error; null on success. */
    public Throwable getError() {
        return error;
    }

    public long getLatency() {
        return summary == null ? 0 : summary.getElapsedTime().getTotalServerTimeUs();
    }

    public PlanInfoNode getPlanDesc() {
        return summary == null ? null : new PlanInfoNode(summary.getPlanInfo());
    }

    /** Final statistics are populated only after a successful, normally terminated stream. */
    public ExtraInfo getExtraInfo() {
        if (summary == null) {
            return new ExtraInfo();
        }
        ExtraInfo extraInfo = new ExtraInfo();
        QueryStats queryStats = summary.getQueryStats();
        extraInfo.setAffectedNodes(queryStats.getNumAffectedNodes());
        extraInfo.setAffectedEdges(queryStats.getNumAffectedEdges());
        extraInfo.setCursor(cursor.toString(Charsets.UTF_8));
        extraInfo.setParseTimeUs(summary.getElapsedTime().getParseTimeUs());
        extraInfo.setBuildTimeUs(summary.getElapsedTime().getBuildTimeUs());
        extraInfo.setOptimizeTimeUs(summary.getElapsedTime().getOptimizeTimeUs());
        extraInfo.setSerializeTimeUs(summary.getElapsedTime().getSerializeTimeUs());
        extraInfo.setTotalServerTimeUs(summary.getElapsedTime().getTotalServerTimeUs());
        extraInfo.setNumWarnings(summary.getNumWarnings());
        extraInfo.setNumExportedRecords(queryStats.getNumExportedRecords());
        extraInfo.setExportPaths(queryStats.getExportedPathsList());
        return extraInfo;
    }

    public boolean isDone() {
        return done.get();
    }

    @Override
    public void close() {
        closed.set(true);
        finish(new CancellationException("streaming result was closed"));
    }

    private void readUntilMetadata() {
        while (schema == null && !done.get() && !closed.get()) {
            if (!readResponse()) {
                return;
            }
        }
    }

    private boolean readResponse() {
        if (done.get() || closed.get()) {
            return false;
        }
        final StreamingExecuteResponse response;
        try {
            if (!responses.hasNext()) {
                fail(new IllegalStateException(
                        "stream ended before final response; result is incomplete"));
                return false;
            }
            response = responses.next();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        }

        try {
            switch (response.getResponseCase()) {
                case METADATA:
                    acceptMetadata(response.getMetadata());
                    return true;
                case BATCH:
                    acceptBatch(response.getBatch());
                    return true;
                case FINAL:
                    acceptFinal(response);
                    return false;
                case RESPONSE_NOT_SET:
                default:
                    throw new IllegalStateException(
                            "stream response has no recognized payload");
            }
        } catch (RuntimeException e) {
            fail(e);
            return false;
        }
    }

    private void acceptMetadata(VectorTableMetaData metadata) {
        if (schema != null || metadata == null || !metadata.hasRowType()) {
            throw new IllegalStateException("invalid or duplicate streaming metadata");
        }
        int columns = metadata.getRowType().getNumColumns();
        if (columns != metadata.getRowType().getColumnNamesCount()
                || columns != metadata.getRowType().getColumnTypesCount()) {
            throw new IllegalStateException(
                    "streaming metadata has inconsistent column counts");
        }
        if (metadata.getNumRecords() != 0 || metadata.getNumBatches() != 0) {
            throw new IllegalStateException("streaming metadata contains result totals");
        }
        schema = new ResultSchema(metadata);
    }

    private void acceptBatch(VectorBatch batch) {
        if (schema == null || batch == null
                || batch.getVectorsCount() != schema.getColumnNames().size()) {
            throw new IllegalStateException("streaming batch does not match metadata");
        }
        int rows = 0;
        if (batch.getVectorsCount() > 0) {
            rows = batch.getVectors(0).getCommonMetaData().getNumRecords();
            for (int index = 1; index < batch.getVectorsCount(); index++) {
                if (batch.getVectors(index).getCommonMetaData().getNumRecords() != rows) {
                    throw new IllegalStateException(
                            "inconsistent streaming vector row counts");
                }
            }
        }
        if (rows == 0) {
            throw new IllegalStateException("stream contains an empty batch");
        }
        currentTable = new ResultTable(schema, batch, rows);
    }

    private void acceptFinal(StreamingExecuteResponse response) {
        if (!response.getFinal().hasStatus()) {
            throw new IllegalStateException("stream final has no status");
        }
        Status status = response.getFinal().getStatus();
        finalStatus = status;
        String code = status.getCode().toString(Charsets.UTF_8);
        RuntimeException statusError = null;
        if (!ErrorCode.SUCCESSFUL_COMPLETION.code.equals(code)) {
            statusError = new IllegalStateException(
                    "server returned " + code + ": "
                            + status.getMessage().toString(Charsets.UTF_8));
        }

        try {
            if (responses.hasNext()) {
                throw new IllegalStateException("stream has a response after final");
            }
        } catch (RuntimeException e) {
            if (statusError == null) {
                statusError = new IllegalStateException(
                        "stream did not end normally after final response", e);
            }
        }

        if (statusError == null) {
            synchronized (stateLock) {
                if (!done.get()) {
                    summary = response.getFinal().hasSummary()
                            ? response.getFinal().getSummary() : null;
                    cursor = response.getFinal().getCursor();
                }
            }
        }
        finish(statusError);
    }

    private void fail(Throwable failure) {
        finish(failure == null ? new IllegalStateException("streaming query failed") : failure);
    }

    private void finish(Throwable failure) {
        synchronized (stateLock) {
            if (!done.get()) {
                error = failure;
                done.set(true);
            }
        }
        if (released.compareAndSet(false, true)) {
            context.cancel(failure);
            release.run();
        }
    }
}
