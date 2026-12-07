/* Copyright (c) 2026 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.decode;

import com.vesoft.nebula.driver.graph.decode.datatype.DataType;
import com.vesoft.nebula.driver.graph.decode.datatype.ValueTypeParser;
import com.vesoft.nebula.driver.graph.decode.struct.ResultGraphSchemas;
import com.vesoft.nebula.proto.graph.ValueType;
import com.vesoft.nebula.proto.graph.VectorTableMetaData;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Parsed metadata shared by all batches of one result. */
public final class ResultSchema {

    private final ByteOrder          byteOrder;
    private final ResultGraphSchemas graphSchemas;
    private final int                timeZoneOffset;
    private final List<String>       columnNames;
    private final List<DataType>     columnDataTypes;

    public ResultSchema(VectorTableMetaData metadata) {
        if (metadata == null || !metadata.hasRowType()) {
            throw new IllegalArgumentException("result metadata has no row type");
        }
        this.byteOrder = metadata.getIsLittleEndian()
                ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        this.graphSchemas = new ResultGraphSchemas(metadata.getGraphSchemaList());
        this.timeZoneOffset = metadata.getTimeZoneOffset();
        this.columnNames = Collections.unmodifiableList(
                new ArrayList<>(metadata.getRowType().getColumnNamesList()));

        ValueTypeParser valueTypeParser = new ValueTypeParser(byteOrder);
        List<DataType> types = new ArrayList<>();
        for (ValueType type : metadata.getRowType().getColumnTypesList()) {
            types.add(valueTypeParser.getDataType(new BytesReader(type.getValueType())));
        }
        this.columnDataTypes = Collections.unmodifiableList(types);
    }

    public List<String> getColumnNames() {
        return columnNames;
    }

    public List<ColumnType> getColumnTypes() {
        List<ColumnType> types = new ArrayList<>(columnDataTypes.size());
        for (DataType dataType : columnDataTypes) {
            types.add(dataType.getType());
        }
        return types;
    }

    ByteOrder getByteOrder() {
        return byteOrder;
    }

    List<DataType> getColumnDataTypes() {
        return columnDataTypes;
    }

    ValueParser newValueParser() {
        return new ValueParser(graphSchemas, timeZoneOffset, byteOrder);
    }
}
