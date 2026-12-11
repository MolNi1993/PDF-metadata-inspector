package com.tom_roush.pdfbox.android;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** JVM test shim: serves the PDFBox-Android assets from a directory (-Dpdfbox.assets). */
public class PDFBoxResourceLoader {
    public static void init(android.content.Context context) { }
    public static boolean isReady() { return true; }
    public static InputStream getStream(String path) throws IOException {
        File f = new File(System.getProperty("pdfbox.assets", "/tmp/pdfboxaar/assets"), path);
        if (!f.exists()) throw new IOException("asset not found: " + f);
        return new FileInputStream(f);
    }
}
