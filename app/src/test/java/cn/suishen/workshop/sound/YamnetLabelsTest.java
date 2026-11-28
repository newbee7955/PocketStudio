package cn.suishen.workshop.sound;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class YamnetLabelsTest {
    @Test public void readsOrderedLabelsFromEmbeddedZipAfterFlatbuffer() throws Exception {
        File model = File.createTempFile("yamnet-labels", ".tflite");
        try {
            try (FileOutputStream bytes = new FileOutputStream(model)) {
                bytes.write(new byte[]{28, 0, 0, 0, 'T', 'F', 'L', '3', 0, 0});
                try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                    zip.putNextEntry(new ZipEntry("yamnet_label_list.txt"));
                    zip.write("Speech\nDing-dong\nKnock\n".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                    zip.putNextEntry(new ZipEntry("other.txt"));
                    zip.write(1);
                }
            }
            assertEquals(Arrays.asList("Speech", "Ding-dong", "Knock"), YamnetLabels.read(model));
        } finally { model.delete(); }
    }
}
