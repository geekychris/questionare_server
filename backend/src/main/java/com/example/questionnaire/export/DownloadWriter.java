package com.example.questionnaire.export;

import java.io.IOException;
import java.util.Map;

/** A file being written row by row: CSV or Parquet. */
interface DownloadWriter {

    void write(Map<String, Object> row) throws IOException;

    /** Finishes the file (Parquet writes its footer); does not close the underlying stream. */
    void close() throws IOException;
}
