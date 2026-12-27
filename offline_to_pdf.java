/* offline_to_pdf.java

Description:
	Converts an extracted offline ebook (from offline.java) to a PDF file.
	Reads content.opf for spine order, decompresses svgz pages, renders them
	via Apache Batik (rasterised at TARGET_DPI dpi) and assembles the pages with Apache PDFBox.
	The input folder is hardcoded: same OUTPUT_DIR used by offline.java.

Dependencies (JARs placed alongside this file):
	pdfbox-app  — https://pdfbox.apache.org/
	batik-all   — https://xmlgraphics.apache.org/batik/

Compile:
	javac -cp .:pdfbox-app-*.jar:batik-all-*.jar offline_to_pdf.java

Run:
	java -jar target/offline_to_pdf.jar [bookId]
*/

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.batik.transcoder.*;
import org.apache.batik.transcoder.SVGAbstractTranscoder;
import org.apache.batik.transcoder.image.JPEGTranscoder;

public class offline_to_pdf {

	static final String OUTPUT_DIR   = "./offline_books";
	static final float  JPEG_QUALITY = 0.90f;
	static final float  TARGET_DPI   = 150.0f;

	public static void main(String[] args) {
		if (args.length == 0) {
			listBooks();
		} else {
			try {
				convertBook(args[0]);
			} catch (Exception e) {
				System.err.println("Error: " + e.getMessage());
				System.exit(1);
			}
		}
	}

	static void listBooks() {
		File dir = new File(OUTPUT_DIR);
		String[] entries = dir.exists()
			? dir.list((d, n) -> new File(d, n).isDirectory())
			: null;
		if (entries == null || entries.length == 0) {
			System.out.println("No books found in " + OUTPUT_DIR);
			System.out.println("Run  java -jar target/offline.jar  first.");
			return;
		}
		Arrays.sort(entries);
		System.out.println("Available books:");
		for (String id : entries) {
			String opfPath = OUTPUT_DIR + "/" + id + "/OPS/content.opf";
			String title = id;
			try {
				String xml = Files.readString(Paths.get(opfPath));
				Matcher m = Pattern.compile("<dc:title>([^<]+)</dc:title>").matcher(xml);
				if (m.find()) title = m.group(1);
			} catch (Exception ignored) {}
			System.out.println("  " + id + ": " + title);
		}
		System.out.println("\nUsage:  java -jar target/offline_to_pdf.jar <bookId>");
	}

	static void convertBook(String bookId) throws Exception {
		Path opsDir  = Paths.get(OUTPUT_DIR, bookId, "OPS");
		Path opfPath = opsDir.resolve("content.opf");

		if (!Files.exists(opfPath)) {
			System.err.println("content.opf not found at " + opfPath);
			System.exit(1);
		}

		System.out.println("Parsing content.opf…");
		String opfContent = Files.readString(opfPath);

		DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		dbf.setNamespaceAware(false);
		dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
		Document opf = dbf.newDocumentBuilder().parse(new InputSource(new StringReader(opfContent)));

// Title
		NodeList dcTitles = opf.getElementsByTagName("dc:title");
		String title = dcTitles.getLength() > 0
			? dcTitles.item(0).getTextContent().trim()
			: bookId;
		System.out.println("Title: " + title);

// Manifest: id -> href map (image types only)
		Map<String, String> items = new LinkedHashMap<>();
		NodeList itemNodes = opf.getElementsByTagName("item");
		for (int i = 0; i < itemNodes.getLength(); i++) {
			Element el = (Element) itemNodes.item(i);
			String mt = el.getAttribute("media-type");
			if (mt.equals("image/svg+xml") || mt.equals("image/png") || mt.equals("image/jpeg"))
				items.put(el.getAttribute("id"), el.getAttribute("href"));
		}

// Spine: ordered list of idrefs
		List<String> spine = new ArrayList<>();
		NodeList itemrefs = opf.getElementsByTagName("itemref");
		for (int i = 0; i < itemrefs.getLength(); i++)
			spine.add(((Element) itemrefs.item(i)).getAttribute("idref"));
		System.out.println("Pages in spine: " + spine.size());

// Detect page dimensions from the first spine item's SVG viewBox
		float pageWidth = 595.0f, pageHeight = 842.0f;
		if (!spine.isEmpty()) {
			String firstId   = spine.get(0);
			String firstHref = items.get("images" + firstId + "svgz");
			if (firstHref == null) firstHref = items.get("images" + firstId + "png");
			if (firstHref != null && firstHref.endsWith(".svgz")) {
				try {
					String svgText = gunzip(Files.readAllBytes(opsDir.resolve(firstHref)));
					Matcher m = Pattern.compile(
						"viewBox=\"[^\"]*\\s(\\d+(?:\\.\\d+)?)\\s(\\d+(?:\\.\\d+)?)\""
					).matcher(svgText);
					if (m.find()) {
						pageWidth  = Float.parseFloat(m.group(1));
						pageHeight = Float.parseFloat(m.group(2));
					}
				} catch (Exception ignored) {}
			}
		}
		System.out.println("Page size: " + pageWidth + " × " + pageHeight + " pt");

		String outFile = title.replaceAll("[^a-zA-Z0-9.\\-]", "_") + ".pdf";
		System.out.println("Output: " + outFile);

		int ok = 0, skipped = 0;

		try (PDDocument pdfDoc = new PDDocument()) {
			for (int i = 0; i < spine.size(); i++) {
				String idref = spine.get(i);
				System.out.printf("\r  Page %d/%d  (%s)   ", i + 1, spine.size(), idref);
				System.out.flush();

				String svgHref = items.get("images" + idref + "svgz");
				String pngHref = items.get("images" + idref + "png");
				String jpgHref = items.get("images" + idref + "jpg");
				if (jpgHref == null) jpgHref = items.get("images" + idref + "jpeg");

				PDPage page = new PDPage(new PDRectangle(pageWidth, pageHeight));
				pdfDoc.addPage(page);

				try {
					byte[] imgBytes;
					if (svgHref != null) {
						String svgText = gunzip(Files.readAllBytes(opsDir.resolve(svgHref)));
						String svgUri  = opsDir.resolve(svgHref).toAbsolutePath().toUri().toString();
						imgBytes = svgToJpeg(svgText, svgUri, pageWidth, pageHeight);
					} else if (pngHref != null) {
						imgBytes = Files.readAllBytes(opsDir.resolve(pngHref));
					} else if (jpgHref != null) {
						imgBytes = Files.readAllBytes(opsDir.resolve(jpgHref));
					} else {
						System.out.printf("%n  Skipped %s: no image found in manifest%n", idref);
						skipped++;
						continue;
					}

					PDImageXObject img = PDImageXObject.createFromByteArray(pdfDoc, imgBytes, idref);
					try (PDPageContentStream cs = new PDPageContentStream(pdfDoc, page)) {
						cs.drawImage(img, 0, 0, pageWidth, pageHeight);
					}
					ok++;
				} catch (Exception err) {
					System.out.printf("%n  Error on %s: %s%n", idref, err.getMessage());
					skipped++;
				}
			}
			System.out.println();
			pdfDoc.save(outFile);
		}

		System.out.printf("%nDone: %d pages written, %d skipped%n", ok, skipped);
		System.out.println("PDF saved to: " + outFile);
	}

	static String gunzip(byte[] data) throws IOException {
		try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
			return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

// Render an SVG (text + its original file URI for relative-reference resolution)
// to JPEG bytes at TARGET_DPI.  Key=width/height are in pixels (not PDF points).
	static byte[] svgToJpeg(String svgText, String baseUri, float pdfWidth, float pdfHeight)
			throws TranscoderException {
		JPEGTranscoder tc = new JPEGTranscoder();
		tc.addTranscodingHint(JPEGTranscoder.KEY_QUALITY,
			Float.valueOf(JPEG_QUALITY));
		tc.addTranscodingHint(SVGAbstractTranscoder.KEY_WIDTH,
			Float.valueOf(pdfWidth  / 72.0f * TARGET_DPI));
		tc.addTranscodingHint(SVGAbstractTranscoder.KEY_HEIGHT,
			Float.valueOf(pdfHeight / 72.0f * TARGET_DPI));

		TranscoderInput input = new TranscoderInput(new StringReader(svgText));
		input.setURI(baseUri);   // lets Batik resolve relative image references

		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		tc.transcode(input, new TranscoderOutput(baos));
		return baos.toByteArray();
	}
}
