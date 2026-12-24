/* offline.java

Description:
  A tool to decode the encrypted files that the reader downloads in the Firefox cache.
  The reader stores each ebook page as encrypted .svgz files on disk.
  This code saves the files in clear (unencrypted) format.

Dependencies (download JARs and place them alongside this file):
  sqlite-jdbc  — https://github.com/xerial/sqlite-jdbc/releases
  snappy-java  — https://github.com/xerial/snappy-java/releases

Compile:
  javac -cp .:sqlite-jdbc-*.jar:snappy-java-*.jar offline.java

Run:
  java  -cp .:sqlite-jdbc-*.jar:snappy-java-*.jar offline
*/

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import java.sql.*;
import org.xerial.snappy.Snappy;

public class offline {

    static final String OUTPUT = "./offline_books";

// SCTAG_TYPED_ARRAY_OBJECT: 0xFFFF001F stored LE  -->  bytes 1f 00 ff ff
    static final byte[] TYPED_ARRAY_TAG = {0x1f, 0x00, (byte) 0xff, (byte) 0xff};

// Snappy framing stream-identifier magic
    static final byte[] SNAPPY_FRAMING_MAGIC = {
        (byte) 0xff, 0x06, 0x00, 0x00, 0x73, 0x4e, 0x61, 0x50, 0x70, 0x59
    };

    static String selectProfile() throws Exception {
        String homedir = System.getProperty("user.home");
        System.out.println("Current user homedir='" + homedir + "'");

        Scanner sc = new Scanner(System.in);
        while (true) {
            System.out.print(
                "G: grant permission to access '.mozilla/firefox/' in homedir\n" +
                "C: change folder\n" +
                "E: Exit\n"
            );
            String answer = sc.nextLine().trim();
            char choice = answer.isEmpty() ? 0 : Character.toUpperCase(answer.charAt(0));
            if (choice == 'E') System.exit(0);
            if (choice == 'C') {
                System.out.print("Please type new homedir: ");
                homedir = sc.nextLine().trim();
            }
            if (choice == 'G') break;
        }

        Path iniPath = Paths.get(homedir, ".mozilla", "firefox", "profiles.ini");
        String ini = new String(Files.readAllBytes(iniPath), StandardCharsets.UTF_8);

// Parse profiles.ini sections
        List<String[]> profiles = new ArrayList<>(); // each entry: {name, fullPath}
        for (String section : ini.split("\\r?\\n\\r?\\n")) {
            if (!section.startsWith("[Profile")) continue;
            String name        = iniValue(section, "Name");
            String profilePath = iniValue(section, "Path");
            String relStr      = iniValue(section, "IsRelative");
            boolean isRelative = "1".equals(relStr);
            if (name != null && profilePath != null) {
                String fullPath = isRelative
                    ? Paths.get(homedir, ".mozilla", "firefox", profilePath).toString()
                    : profilePath;
                Path zanFolder = Paths.get(fullPath, "storage", "default",
                                           "https+++webreader.zanichelli.it");
                if (Files.exists(zanFolder)) {
                    profiles.add(new String[]{name, fullPath});
                }
            }
        }

        if (profiles.isEmpty()) {
            System.out.println("No Zanichelli files found in any Firefox profile");
            System.exit(0);
        }

        String profileRoot;
        if (profiles.size() == 1) {
            profileRoot = profiles.get(0)[1];
        } else {
            System.out.println("Profiles found:");
            for (int i = 0; i < profiles.size(); i++) {
                System.out.printf("  %d. %s — %s%n",
                    i + 1, profiles.get(i)[0], profiles.get(i)[1]);
            }
            System.out.print("Choose which profile to use: ");
            int idx = Integer.parseInt(sc.nextLine().trim()) - 1;
            if (idx < 0 || idx >= profiles.size()) idx = 0;
            System.out.println("Working on profile '" + profiles.get(idx)[0] + "'");
            profileRoot = profiles.get(idx)[1];
        }
        return profileRoot;
    }

    static String iniValue(String section, String key) {
        for (String line : section.split("\\r?\\n")) {
            if (line.startsWith(key + "=")) return line.substring(key.length() + 1);
        }
        return null;
    }

// Firefox IDB key encoding: every byte in a stored key is incremented by 1 ("+1 Caesar cipher").
    static byte[] decodeKeyBytes(byte[] raw) {
        byte[] out = new byte[raw.length];
        for (int i = 0; i < raw.length; i++)
            out[i] = (byte) Math.max(0, (raw[i] & 0xff) - 1);
        return out;
    }

// Simple string key: drop the leading type byte, then subtract 1 from each byte.
    static String decodeSimpleKey(byte[] raw) {
        return new String(decodeKeyBytes(Arrays.copyOfRange(raw, 1, raw.length)),
                          StandardCharsets.ISO_8859_1);
    }

// Compound key: 0x80 prefix; parts separated by encoded-null (0x00 on disk).
    static List<String> decodeCompoundKey(byte[] raw) {
        byte[] buf = Arrays.copyOfRange(raw, 1, raw.length); // drop 0x80
        List<String> parts = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= buf.length; i++) {
            if (i == buf.length || buf[i] == 0x00) {
                parts.add(new String(
                    decodeKeyBytes(Arrays.copyOfRange(buf, start, i)),
                    StandardCharsets.ISO_8859_1));
                start = i + 1;
            }
        }
        return parts;
    }

// Structured Clone (SC) wrapper stripping: find first occurrence of 'pattern' in 'buf' starting at 'from'.
    static int indexOf(byte[] buf, byte[] pattern, int from) {
        outer:
        for (int i = from; i <= buf.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++)
                if (buf[i + j] != pattern[j]) continue outer;
            return i;
        }
        return -1;
    }

// Strip the SC wrapper using the embedded byte-length field.
// Layout from tag position:
//   +0 … +3   SCTAG_TYPED_ARRAY_OBJECT (1f 00 ff ff)
//   +4 … +11  byte length as uint64 LE
//   +12 …     actual file content
    static byte[] stripSCWrapper(byte[] buf) {
        int tagPos = indexOf(buf, TYPED_ARRAY_TAG, 0);
        if (tagPos < 0 || tagPos + 12 > buf.length) return buf;

        long byteLength = ByteBuffer.wrap(buf, tagPos + 4, 8)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .getLong();

        if (byteLength > 0 && tagPos + 12 + byteLength <= buf.length)
            return Arrays.copyOfRange(buf, tagPos + 12, (int) (tagPos + 12 + byteLength));

        return Arrays.copyOfRange(buf, tagPos + 12, buf.length);
    }

// Inline SC: decompress the outer Snappy block, then strip the SC wrapper.
    static byte[] extractFromInlineSC(byte[] blob) {
        byte[] buf;
        try {
            buf = Snappy.uncompress(blob);
        } catch (Exception e) {
            buf = blob;
        }
        return stripSCWrapper(buf);
    }

// Snappy framing format decoder used for external .files blobs.
// Format: 10-byte stream identifier, then chunks:
//   [chunk_type:1][chunk_len:3 LE][optional checksum:4][data]
//   chunk_type 0x00 = compressed, 0x01 = uncompressed.
    static byte[] extractFromSnappyFraming(byte[] buf) throws Exception {
        List<byte[]> chunks = new ArrayList<>();
        int pos = 0;

// Skip stream identifier chunk (10 bytes total)
        if (buf.length >= 10 && indexOf(buf, SNAPPY_FRAMING_MAGIC, 0) == 0)
            pos = 10;

        while (pos < buf.length) {
            if (pos + 4 > buf.length) break;
            int chunkType = buf[pos] & 0xff;
            int chunkLen  = (buf[pos + 1] & 0xff)
                          | ((buf[pos + 2] & 0xff) << 8)
                          | ((buf[pos + 3] & 0xff) << 16);
            pos += 4;
            if (pos + chunkLen > buf.length) break;

            byte[] chunkData = Arrays.copyOfRange(buf, pos, pos + chunkLen);
            pos += chunkLen;

            if (chunkType == 0x00) {
// Compressed: 4-byte masked CRC32, then Snappy block
                chunks.add(Snappy.uncompress(Arrays.copyOfRange(chunkData, 4, chunkData.length)));
            } else if (chunkType == 0x01) {
// Uncompressed: 4-byte masked CRC32, then raw data
                chunks.add(Arrays.copyOfRange(chunkData, 4, chunkData.length));
            }
// Other chunk types (skippable / non-data) are ignored.
        }

        int total = 0;
        for (byte[] c : chunks) total += c.length;
        byte[] combined = new byte[total];
        int off = 0;
        for (byte[] c : chunks) {
            System.arraycopy(c, 0, combined, off, c.length);
            off += c.length;
        }
        return stripSCWrapper(combined);
    }

// _confd metadata, key extraction
// Extract the JSON object from the SC blob stored in the 'metadata' IDB store.
// Returns a Map of string fields, or null if parsing fails.
    static Map<String, String> extractConfdJson(byte[] blob) {
        byte[] buf = blob;
        try { buf = Snappy.uncompress(blob); } catch (Exception e) { /* use as-is */ }

// Search for '{"enc.' — specific enough to avoid false starts in binary data.
        byte[] marker = "{\"enc.".getBytes(StandardCharsets.US_ASCII);
        int pos = 0;
        while (true) {
            pos = indexOf(buf, marker, pos);
            if (pos < 0) break;

// Collect printable ASCII bytes, tracking bracket depth to find object end.
            StringBuilder json = new StringBuilder();
            int depth = 0;
            boolean inStr = false;
            for (int i = pos; i < buf.length; i++) {
                int c = buf[i] & 0xff;
                if (c < 0x20 || c > 0x7e) break; // stop at non-printable
                char ch = (char) c;
                json.append(ch);
                if (!inStr) {
                    if      (ch == '{') depth++;
                    else if (ch == '}') { depth--; if (depth == 0) break; }
                    else if (ch == '"') inStr = true;
                } else {
                    if (ch == '"') inStr = false;
                }
            }

            if (depth == 0) {
                Map<String, String> fields = parseJsonStringFields(json.toString());
                if (!fields.isEmpty()) return fields;
            }
            pos++;
        }
        return null;
    }

// Extract all "key":"value" pairs from a flat JSON object string.
    static Map<String, String> parseJsonStringFields(String json) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        while (m.find()) map.put(m.group(1), m.group(2));
        return map;
    }

// AES resource decryption
// RSA-PKCS1v15-decrypt the AES key using the PKCS8 private key stored in _confd.
    static byte[] decryptAesResourceKey(Map<String, String> parsed) {
        try {
            byte[] keyDer = Base64.getDecoder().decode(parsed.get("key"));
            PrivateKey privKey = KeyFactory.getInstance("RSA")
                                           .generatePrivate(new PKCS8EncodedKeySpec(keyDer));
            Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsa.init(Cipher.DECRYPT_MODE, privKey);
            return rsa.doFinal(Base64.getDecoder().decode(parsed.get("enc_resource.key")));
        } catch (Exception e) {
            return null;
        }
    }

// AES-128-CBC decrypt; the content bytes are Base64-encoded ciphertext.
// Key and IV are both the 16-byte AES key (same value, as in the JS source).
    static byte[] aesDecryptResource(byte[] content, byte[] aesKey) throws Exception {
        byte[] ciphertext = Base64.getDecoder().decode(
            new String(content, StandardCharsets.US_ASCII).trim());
        SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, new IvParameterSpec(aesKey));
        return cipher.doFinal(ciphertext);
    }

// Gzip-compress data (equivalent to Node's zlib.gzipSync).
    static byte[] gzipCompress(byte[] data) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(baos)) {
            gz.write(data);
        }
        return baos.toByteArray();
    }


    public static void main(String[] args) throws Exception {

        String profilePath = selectProfile();

        Path idbDir = Paths.get(profilePath, "storage", "default", "https+++webreader.zanichelli.it", "idb");

// Find the .sqlite file in the IDB directory
        String sqliteFile = null;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(idbDir)) {
            for (Path p : ds) {
                if (p.getFileName().toString().endsWith(".sqlite")) {
                    sqliteFile = p.getFileName().toString();
                    break;
                }
            }
        }
        if (sqliteFile == null) {
            System.err.println("No SQLite database found in IDB directory: " + idbDir);
            System.exit(1);
        }

        String idbSqlite = idbDir.resolve(sqliteFile).toString();
        String idbFiles  = idbDir.resolve(sqliteFile.replace(".sqlite", ".files")).toString();

        Files.createDirectories(Paths.get(OUTPUT));

        Class.forName("org.sqlite.JDBC");

        System.out.println("Reading encryption keys from metadata store");

        Map<String, Map<String, String>> bookKeys      = new LinkedHashMap<>();
        Map<String, byte[]>              aesResourceKeys = new LinkedHashMap<>();

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + idbSqlite)) {

            String metaSql = """
SELECT	od.key, od.data
FROM	object_data od
JOIN	object_store os ON od.object_store_id = os.id 
WHERE	os.name = 'metadata' AND typeof(od.data) = 'blob'
""";

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(metaSql)) {
                while (rs.next()) {
                    byte[] keyBytes  = rs.getBytes("key");
                    byte[] dataBytes = rs.getBytes("data");
                    if (keyBytes == null || dataBytes == null) continue;

                    String keyStr = decodeSimpleKey(keyBytes);
                    if (!keyStr.endsWith("_confd")) continue;

                    Map<String, String> parsed = extractConfdJson(dataBytes);
                    if (parsed == null) {
                        System.err.println("\tWarning: could not parse keys for " + keyStr);
                        continue;
                    }

                    String cloudBookId = keyStr.replace("_confd", "");
                    bookKeys.put(cloudBookId, parsed);
                    byte[] aesKey = decryptAesResourceKey(parsed);
                    if (aesKey != null) {
                        aesResourceKeys.put(cloudBookId, aesKey);
                        System.out.println("\tBook " + cloudBookId + ": encryption keys extracted");
                    } else {
                        System.out.println("\tBook " + cloudBookId
                                           + ": keys extracted (no AES resource key)");
                    }
                }
            }

            if (bookKeys.isEmpty()) {
                System.out.println("Could not extract keys");
                return;
            }

// Write keys.json (simple flat serialisation matching JSON.stringify output)
            StringBuilder keysJson = new StringBuilder("{\n");
            boolean firstBook = true;
            for (Map.Entry<String, Map<String, String>> entry : bookKeys.entrySet()) {
                if (!firstBook) keysJson.append(",\n");
                firstBook = false;
                keysJson.append("  \"").append(entry.getKey()).append("\": {\n");
                boolean firstField = true;
                for (Map.Entry<String, String> field : entry.getValue().entrySet()) {
                    if (!firstField) keysJson.append(",\n");
                    firstField = false;
                    keysJson.append("    \"").append(field.getKey()).append("\": \"")
                            .append(field.getValue()).append("\"");
                }
                keysJson.append("\n  }");
            }
            keysJson.append("\n}");
            Files.write(Paths.get(OUTPUT, "keys.json"),
                        keysJson.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println("\t -->  saved to " + OUTPUT + "/keys.json\n");

// extract file stores

            for (String storeName : new String[]{"files_1", "files_2"}) {
                System.out.println("Processing store: " + storeName + "…");

                String fileSql =
                    "SELECT od.key, od.file_ids, od.data " +
                    "FROM object_data od " +
                    "JOIN object_store os ON od.object_store_id = os.id " +
                    "WHERE os.name = ?";

                int ok = 0, skipped = 0;

                try (PreparedStatement ps = conn.prepareStatement(fileSql)) {
                    ps.setString(1, storeName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            byte[] rawKey  = rs.getBytes("key");
                            Object fileIds = rs.getObject("file_ids");
                            byte[] data    = rs.getBytes("data");

                            if (rawKey == null) { skipped++; continue; }

// Must be a compound key (0x80 prefix)
                            if ((rawKey[0] & 0xff) != 0x80) { skipped++; continue; }

                            List<String> parts = decodeCompoundKey(rawKey);
                            if (parts.size() < 2) { skipped++; continue; }

// bookChapter is e.g. "nnnnnnnn_base" or "nnnnnnnn_chapter-01"
                            String bookChapter = parts.get(0);
                            String filePath    = parts.get(1);
                            String bookId      = bookChapter.split("_")[0];

                            Path outPath = Paths.get(OUTPUT, bookId, filePath);
                            Files.createDirectories(outPath.getParent());

                            byte[] content;
                            try {
                                if (fileIds != null) {
// External file: Snappy-framed blob in .files/{n}
// JS: String(file_ids).replace(/\./g, "")
                                    String fileNum = fileIds.toString().replace(".", "");
                                    byte[] extBuf = Files.readAllBytes(
                                        Paths.get(idbFiles, fileNum));
                                    content = extractFromSnappyFraming(extBuf);
                                } else {
// Inline structured clone blob
                                    content = extractFromInlineSC(data);
                                }

                                if (content == null || content.length == 0) {
                                    skipped++;
                                    continue;
                                }

// svgz files are stored as Base64(AES-128-CBC(SVG_text)).
// Detect by absence of gzip magic (1f 8b); decrypt and re-compress.
                                if (filePath.endsWith(".svgz")
                                        && !((content[0] & 0xff) == 0x1f
                                             && (content[1] & 0xff) == 0x8b)) {
                                    byte[] aesKey = aesResourceKeys.get(bookId);
                                    if (aesKey != null) {
                                        try {
                                            byte[] plainSvg = aesDecryptResource(content, aesKey);
                                            content = gzipCompress(plainSvg);
                                        } catch (Exception e) {
                                            System.err.println("\tWarning: svgz decrypt failed for "
                                                + filePath + ": " + e.getMessage());
                                        }
                                    }
                                }

                                Files.write(outPath, content);
                                ok++;

                            } catch (Exception err) {
                                System.err.println("\tWarning: " + filePath
                                                   + ": " + err.getMessage());
                                skipped++;
                            }
                        }
                    }
                }

                System.out.println("\t -->  " + ok + " files written, " + skipped + " skipped\n");
            }
        }

        System.out.println("Done.");
    }
}
