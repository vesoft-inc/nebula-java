/* Copyright (c) 2025 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.decode;

import com.vesoft.nebula.driver.graph.data.ValueWrapper;
import com.vesoft.nebula.proto.graph.VectorBatch;
import com.vesoft.nebula.proto.graph.VectorResultTable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ResultTable {

    private final ResultSchema     schema;
    private final List<VectorBatch> batches;
    private final long              totalNumRecords;
    private final ValueParser       parser;
    private       int               batchIndex           = 0;
    private       Batch             currentBatch;
    private       int               currentBatchRowIndex = 0;


    public ResultTable(VectorResultTable table) {
        if (table == null || !table.hasMeta()) {
            this.schema = null;
            this.batches = Collections.emptyList();
            this.totalNumRecords = 0;
            this.parser = null;
            return;
        }
        if (table.getBatchCount() > 0
                && table.getMeta().getNumBatches() != table.getBatchCount()) {
            throw new IllegalArgumentException(
                    "the number of batches does not match result metadata");
        }
        this.schema = new ResultSchema(table.getMeta());
        this.batches = new ArrayList<>(table.getBatchList());
        this.totalNumRecords = table.getMeta().getNumRecords();
        this.parser = schema.newValueParser();
        bindFirstBatch();
    }

    /** Bind one streaming batch to a previously parsed result schema. */
    public ResultTable(ResultSchema schema, VectorBatch batch, long numRecords) {
        if (schema == null || batch == null) {
            throw new IllegalArgumentException("schema and batch must not be null");
        }
        this.schema = schema;
        this.batches = Collections.singletonList(batch);
        this.totalNumRecords = numRecords;
        this.parser = schema.newValueParser();
        bindFirstBatch();
    }

    private void bindFirstBatch() {
        if (!batches.isEmpty()) {
            currentBatch = new Batch(batches.get(0), schema.getByteOrder());
        }
    }

    /**
     * get the column names of the response
     *
     * @return list of column names
     */
    public List<String> getColumnNames() {
        return schema == null ? Collections.emptyList() : schema.getColumnNames();
    }


    /**
     * get the total data records size of the response
     *
     * @return total number of records
     */
    public long getTotalNumRecords() {
        return totalNumRecords;
    }


    /**
     * parse row record from batch
     *
     * @param index the position of each vector in current batch
     * @return Row
     */
    private Row getRowByIndex(int index) {
        Row row = new com.vesoft.nebula.driver.graph.decode.Row();
        for (int i = 0; i < currentBatch.getVectorsCount(); i++) {
            ValueWrapper value = parser.decodeValueWrapper(currentBatch.getVectors(i),
                                                           schema.getColumnDataTypes().get(i),
                                                           index);
            row.addValue(value);
        }
        return row;
    }


    /**
     * get the next row data
     *
     * @return Row
     */
    public Row next() {
        if (!hasNext()) {
            throw new RuntimeException("no more batch data");
        }
        Row row = getRowByIndex(currentBatchRowIndex);
        currentBatchRowIndex++;
        return row;
    }

    public boolean hasNext() {
        while (currentBatch != null && currentBatchRowIndex >= currentBatchRowSize()) {
            batchIndex++;
            if (batchIndex >= batches.size()) {
                currentBatch = null;
                return false;
            }
            currentBatchRowIndex = 0;
            currentBatch = new Batch(batches.get(batchIndex), schema.getByteOrder());
        }
        return currentBatch != null && currentBatchRowIndex < currentBatchRowSize();
    }

    private long currentBatchRowSize() {
        if (currentBatch.getVectorsCount() > 0) {
            return currentBatch.getBatchRowSize();
        }
        // A zero-column result carries its row count only in table metadata.
        return batches.size() == 1 ? totalNumRecords : 0;
    }

}
