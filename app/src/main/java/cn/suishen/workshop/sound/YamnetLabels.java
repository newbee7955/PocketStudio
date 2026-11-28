package cn.suishen.workshop.sound;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

final class YamnetLabels {
    private static final String NAME = "yamnet_label_list.txt";
    private static final byte[] NAME_BYTES = NAME.getBytes(StandardCharsets.US_ASCII);

    // Some Android ZIP readers require a local header at byte zero. The .tflite
    // begins with a flatbuffer and stores its associated ZIP entries at the end.
    static List<String> read(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            FileChannel channel = input.getChannel();
            ByteBuffer model = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()).order(ByteOrder.LITTLE_ENDIAN);
            for (int offset = model.limit() - 30 - NAME_BYTES.length; offset >= 0; offset--) {
                if (model.getInt(offset) != 0x04034b50 || model.getShort(offset + 26) != NAME_BYTES.length) continue;
                int i = 0;
                while (i < NAME_BYTES.length && model.get(offset + 30 + i) == NAME_BYTES[i]) i++;
                if (i != NAME_BYTES.length) continue;
                channel.position(offset);
                try (ZipInputStream zip = new ZipInputStream(input)) {
                    if (!NAME.equals(zip.getNextEntry().getName())) throw new IOException("声音模型标签文件名无效");
                    BufferedReader reader = new BufferedReader(new InputStreamReader(zip, StandardCharsets.UTF_8));
                    List<String> labels = new ArrayList<>();
                    String line;
                    while ((line = reader.readLine()) != null) labels.add(line);
                    return labels;
                }
            }
            throw new IOException("声音模型缺少内置标签列表");
        }
    }
}
