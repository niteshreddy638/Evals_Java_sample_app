package com.browserstack.sample;

import com.browserstack.aisdk.TestOps;
import com.browserstack.aisdk.pii.CustomScrubFn;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@SpringBootApplication
public class SampleApp {

    private static final Map<String, String> dotEnv = loadDotEnv();

    public static void main(String[] args) {
        SpringApplication.run(SampleApp.class, args);
    }

    @Bean
    public TestOps testOps() {
        // Supports both pk+sk and writeOnlyKey (via AISDK_WRITE_ONLY_KEY env var).
        // The mask function is applied to every input/output/metadata value before ingestion.
        // Replace PII_SCRUBBER with your own logic (presidio, custom NER, etc.) in production.
        TestOps sdk = TestOps.fromEnv(PII_SCRUBBER);
        sdk.observe().init();
        return sdk;
    }

    // ── PII scrubber — demo regex for email / phone / SSN / credit-card ────

    private static final Pattern EMAIL_RX = Pattern.compile(
        "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PHONE_RX = Pattern.compile(
        "\\b(?:\\+?1[-.\\s]?)?\\(?\\d{3}\\)?[-.\\s]?\\d{3}[-.\\s]?\\d{4}\\b");
    private static final Pattern SSN_RX = Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");
    private static final Pattern CREDIT_CARD_RX = Pattern.compile(
        "\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b");

    static final CustomScrubFn PII_SCRUBBER = SampleApp::scrub;

    @SuppressWarnings("unchecked")
    private static Object scrub(Object value) {
        if (value == null) return null;
        if (value instanceof String) return scrubString((String) value);
        if (value instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            ((Map<String, Object>) value).forEach((k, v) -> out.put(k, scrub(v)));
            return out;
        }
        if (value instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object item : (List<Object>) value) out.add(scrub(item));
            return out;
        }
        return value;
    }

    private static String scrubString(String s) {
        String out = CREDIT_CARD_RX.matcher(s).replaceAll("[REDACTED-CC]");
        out = SSN_RX.matcher(out).replaceAll("[REDACTED-SSN]");
        out = EMAIL_RX.matcher(out).replaceAll("[REDACTED-EMAIL]");
        out = PHONE_RX.matcher(out).replaceAll("[REDACTED-PHONE]");
        return out;
    }

    /**
     * Get env var from System.getenv first, then fall back to .env file.
     */
    public static String env(String key) {
        String val = System.getenv(key);
        if (val != null && !val.isBlank()) return val;
        return dotEnv.getOrDefault(key, null);
    }

    private static Map<String, String> loadDotEnv() {
        Map<String, String> map = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new FileReader(".env"))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String val = line.substring(eq + 1).trim();
                // Strip surrounding quotes
                if ((val.startsWith("\"") && val.endsWith("\"")) ||
                    (val.startsWith("'") && val.endsWith("'"))) {
                    val = val.substring(1, val.length() - 1);
                }
                map.put(key, val);
            }
        } catch (Exception ignored) {}
        return map;
    }
}
