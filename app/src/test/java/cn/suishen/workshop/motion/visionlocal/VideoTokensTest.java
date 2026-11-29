package cn.suishen.workshop.motion.visionlocal;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class VideoTokensTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    @Test public void appliesByteLevelMergesAndSplitsDigitsBeforeMerging() throws Exception {
        File file = tmp.newFile("tokenizer.json");
        String model = "{\"model\":{\"vocab\":{\"c\":0,\"a\":1,\"t\":2,\"Ġ\":3,\"1\":4,\"2\":5," +
                "\"ca\":6,\"cat\":7,\"12\":8,\"Ã\":9,\"©\":10,\"Ã©\":11},\"merges\":[" +
                "[\"c\",\"a\"],[\"ca\",\"t\"],[\"1\",\"2\"],[\"Ã\",\"©\"]]}}";
        Files.write(file.toPath(), model.getBytes(StandardCharsets.UTF_8));
        VideoTokens tokens = new VideoTokens(file);
        assertEquals(Arrays.asList(7, 3, 4, 5, 3, 11), tokens.encode("cat 12 é"));
        assertEquals("cat 12 é", tokens.decode(tokens.encode("cat 12 é")));
        assertEquals(Arrays.asList(0, 1), tokens.encode("c\u0004a"));
    }
}
