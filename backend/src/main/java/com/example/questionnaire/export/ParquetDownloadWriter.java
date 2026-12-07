package com.example.questionnaire.export;

import org.apache.parquet.example.data.Group;
import org.apache.parquet.example.data.simple.SimpleGroupFactory;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.example.ExampleParquetWriter;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.io.OutputFile;
import org.apache.parquet.io.PositionOutputStream;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.apache.parquet.schema.Type;
import org.apache.parquet.schema.Types;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Writes a flat Parquet file straight to an output stream through parquet-hadoop's {@link OutputFile} API
 * (configured with parquet's own {@code PlainParquetConfiguration}; no Hadoop runtime, no temp file). Columns
 * are optional (null = unanswered) except the submission id; rating and NPS answers are INT64, the rest
 * UTF8 (multiple choice as a JSON array). Uncompressed, so no native codec is needed.
 */
class ParquetDownloadWriter implements DownloadWriter {

    enum Kind { STRING, INT64, INT32, DOUBLE }

    /** One column: its name and kind. */
    record Col(String name, Kind kind, boolean required) {
    }

    private final ParquetWriter<Group> writer;
    private final SimpleGroupFactory groups;
    private final List<Col> cols;
    private final ExportService export;

    ParquetDownloadWriter(OutputStream stream, List<Col> cols, ExportService export) throws IOException {
        this.cols = cols;
        this.export = export;
        List<Type> fields = new ArrayList<>();
        for (Col c : cols) {
            Types.PrimitiveBuilder<org.apache.parquet.schema.PrimitiveType> b = switch (c.kind()) {
                case STRING -> Types.primitive(PrimitiveTypeName.BINARY, c.required() ? org.apache.parquet.schema.Type.Repetition.REQUIRED : org.apache.parquet.schema.Type.Repetition.OPTIONAL)
                        .as(LogicalTypeAnnotation.stringType());
                case INT64 -> Types.primitive(PrimitiveTypeName.INT64, c.required() ? org.apache.parquet.schema.Type.Repetition.REQUIRED : org.apache.parquet.schema.Type.Repetition.OPTIONAL);
                case INT32 -> Types.primitive(PrimitiveTypeName.INT32, c.required() ? org.apache.parquet.schema.Type.Repetition.REQUIRED : org.apache.parquet.schema.Type.Repetition.OPTIONAL);
                case DOUBLE -> Types.primitive(PrimitiveTypeName.DOUBLE, c.required() ? org.apache.parquet.schema.Type.Repetition.REQUIRED : org.apache.parquet.schema.Type.Repetition.OPTIONAL);
            };
            fields.add(b.named(c.name()));
        }
        MessageType schema = new MessageType("survey_export", fields);
        this.groups = new SimpleGroupFactory(schema);
        this.writer = ExampleParquetWriter.builder(new StreamOutputFile(stream))
                .withType(schema)
                .withConf(new PlainParquetConfiguration())
                .withCompressionCodec(CompressionCodecName.UNCOMPRESSED)
                .build();
    }

    @Override
    public void write(Map<String, Object> row) throws IOException {
        Group g = groups.newGroup();
        for (Col c : cols) {
            Object v = row.get(c.name());
            if (v == null) {
                continue;
            }
            switch (c.kind()) {
                case STRING -> g.add(c.name(), export.cell(v));
                case INT64 -> {
                    Long n = asLong(v);
                    if (n != null) g.add(c.name(), n);
                }
                case INT32 -> {
                    Long n = asLong(v);
                    if (n != null) g.add(c.name(), (int) (long) n);
                }
                case DOUBLE -> {
                    if (v instanceof Number n) g.add(c.name(), n.doubleValue());
                }
            }
        }
        writer.write(g);
    }

    private static Long asLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }

    /** An {@link OutputFile} over a plain stream: Parquet only needs the byte position. */
    private static final class StreamOutputFile implements OutputFile {
        private final OutputStream out;

        StreamOutputFile(OutputStream out) {
            this.out = out;
        }

        @Override public PositionOutputStream create(long blockSizeHint) { return stream(); }
        @Override public PositionOutputStream createOrOverwrite(long blockSizeHint) { return stream(); }
        @Override public boolean supportsBlockSize() { return false; }
        @Override public long defaultBlockSize() { return 0; }

        private PositionOutputStream stream() {
            return new PositionOutputStream() {
                private long pos;

                @Override public long getPos() { return pos; }
                @Override public void write(int b) throws IOException { out.write(b); pos++; }
                @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); pos += len; }
                @Override public void flush() throws IOException { out.flush(); }
                @Override public void close() { /* the response stream is closed by the container */ }
            };
        }
    }
}
