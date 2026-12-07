package com.example.questionnaire.export;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Streams rows as CSV (RFC 4180 quoting and the formula guard of {@link ExportService#joinCsv}). */
class CsvDownloadWriter implements DownloadWriter {

    private final Writer out;
    private final List<String> columns;
    private final ExportService export;

    CsvDownloadWriter(OutputStream stream, List<String> columns, ExportService export) throws IOException {
        this.out = new OutputStreamWriter(stream, StandardCharsets.UTF_8);
        this.columns = columns;
        this.export = export;
        out.write(ExportService.joinCsv(columns));
        out.write("\r\n");
    }

    @Override
    public void write(Map<String, Object> row) throws IOException {
        out.write(ExportService.joinCsv(columns.stream().map(c -> export.cell(row.get(c))).toList()));
        out.write("\r\n");
    }

    @Override
    public void close() throws IOException {
        out.flush();
    }
}
