package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PayrollDependencyTest {
    @Test
    void 다른_모듈은_원장_쓰기와_값_타입만_참조한다() throws IOException {
        Path root = Path.of("src/main/java/com/glassehr");
        Pattern forbidden = Pattern.compile("\\bcom\\.glassehr\\.payroll\\.(?!PayrollInput(?:Writer|Item|Source)\\b)");
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java") && !p.startsWith(root.resolve("payroll"))).toList()) {
                assertThat(forbidden.matcher(Files.readString(file)).find()).as("%s", file).isFalse();
            }
        }
    }
}
