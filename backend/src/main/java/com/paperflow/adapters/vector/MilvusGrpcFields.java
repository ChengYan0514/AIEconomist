package com.paperflow.adapters.vector;

import com.paperflow.vector.VectorIndex.Row;
import io.milvus.grpc.*;

import java.util.List;
import java.util.function.Function;

import static com.paperflow.vector.model.VectorOptions.DIMENSION;

final class MilvusGrpcFields {
    private MilvusGrpcFields() {}

    static List<FieldData> encode(List<Row> rows) {
        var years = LongArray.newBuilder();
        var sequences = ArrayArray.newBuilder().setElementType(DataType.Int64);
        var vectors = FloatArray.newBuilder();
        for (var row : rows) {
            years.addData(row.publication_year());
            var sequence = LongArray.newBuilder();
            for (long block : row.block_seq()) sequence.addData(block);
            sequences.addData(ScalarField.newBuilder().setLongData(sequence));
            for (float value : row.dense_vector()) vectors.addData(value);
        }
        return List.of(
                strings("chunk_id", rows, Row::chunk_id), strings("work_id", rows, Row::work_id),
                strings("source_id", rows, Row::source_id), strings("doi", rows, Row::doi),
                strings("section_title", rows, Row::section_title), strings("text", rows, Row::text),
                field("publication_year", DataType.Int64).setScalars(ScalarField.newBuilder().setLongData(years)).build(),
                field("block_seq", DataType.Array).setScalars(ScalarField.newBuilder().setArrayData(sequences)).build(),
                field("dense_vector", DataType.FloatVector).setVectors(VectorField.newBuilder()
                        .setDim(DIMENSION).setFloatVector(vectors)).build());
    }

    private static FieldData strings(String name, List<Row> rows, Function<Row, String> value) {
        var data = StringArray.newBuilder();
        rows.forEach(row -> data.addData(value.apply(row)));
        return field(name, DataType.VarChar).setScalars(ScalarField.newBuilder().setStringData(data)).build();
    }

    private static FieldData.Builder field(String name, DataType type) {
        return FieldData.newBuilder().setFieldName(name).setType(type);
    }
}
