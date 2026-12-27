TARGET      := target
SQLITE_VER  := 3.55.0.0
SNAPPY_VER  := 1.1.10.7
PDFBOX_VER      := 3.0.4
BATIK_VER       := 1.17
XMLAPIS_EXT_VER := 1.3.04
XMLGFX_VER      := 2.9

SQLITE_JAR      := sqlite-jdbc-$(SQLITE_VER).jar
SNAPPY_JAR      := snappy-java.jar
PDFBOX_JAR      := pdfbox-app-$(PDFBOX_VER).jar
BATIK_JAR       := batik-all-$(BATIK_VER).jar
XMLAPIS_EXT_JAR := xml-apis-ext-$(XMLAPIS_EXT_VER).jar
XMLGFX_JAR      := xmlgraphics-commons-$(XMLGFX_VER).jar

MAVEN       := https://repo1.maven.org/maven2

ifndef JAVA_HOME
$(warning Set JAVA_HOME environment variable)
endif

JAVA  := $(JAVA_HOME)/bin/java
JAVAC := $(JAVA_HOME)/bin/javac
JAR   := $(JAVA_HOME)/bin/jar

.PHONY: all run run-pdf clean

all: $(TARGET)/offline.jar $(TARGET)/offline_to_pdf.jar

$(SQLITE_JAR):
	curl -fL -o $@ $(MAVEN)/org/xerial/sqlite-jdbc/$(SQLITE_VER)/sqlite-jdbc-$(SQLITE_VER).jar

$(SNAPPY_JAR):
	curl -fL -o $@ $(MAVEN)/org/xerial/snappy/snappy-java/$(SNAPPY_VER)/snappy-java-$(SNAPPY_VER).jar

$(PDFBOX_JAR):
	curl -fL -o $@ $(MAVEN)/org/apache/pdfbox/pdfbox-app/$(PDFBOX_VER)/$(PDFBOX_JAR)

$(BATIK_JAR):
	curl -fL -o $@ $(MAVEN)/org/apache/xmlgraphics/batik-all/$(BATIK_VER)/$(BATIK_JAR)

$(TARGET)/offline.jar: offline.java $(SQLITE_JAR) $(SNAPPY_JAR)
	mkdir -p $(TARGET)/fatjar
	$(JAVAC) --release 21 -cp .:$(SQLITE_JAR):$(SNAPPY_JAR) -d $(TARGET) $<
	cd $(TARGET)/fatjar && $(JAR) xf ../../$(SQLITE_JAR) && $(JAR) xf ../../$(SNAPPY_JAR)
	cp $(TARGET)/offline.class $(TARGET)/fatjar/
	$(JAR) cfe $@ offline -C $(TARGET)/fatjar .

$(XMLAPIS_EXT_JAR):
	curl -fL -o $@ $(MAVEN)/xml-apis/xml-apis-ext/$(XMLAPIS_EXT_VER)/$(XMLAPIS_EXT_JAR)

$(XMLGFX_JAR):
	curl -fL -o $@ $(MAVEN)/org/apache/xmlgraphics/xmlgraphics-commons/$(XMLGFX_VER)/$(XMLGFX_JAR)

$(TARGET)/offline_to_pdf.jar: offline_to_pdf.java $(PDFBOX_JAR) $(BATIK_JAR) $(XMLAPIS_EXT_JAR) $(XMLGFX_JAR)
	mkdir -p $(TARGET)/fatjar2
	$(JAVAC) --release 21 -cp .:$(PDFBOX_JAR):$(BATIK_JAR):$(XMLAPIS_EXT_JAR):$(XMLGFX_JAR) -d $(TARGET) $<
	cd $(TARGET)/fatjar2 && $(JAR) xf ../../$(PDFBOX_JAR) && $(JAR) xf ../../$(BATIK_JAR) && $(JAR) xf ../../$(XMLAPIS_EXT_JAR) && $(JAR) xf ../../$(XMLGFX_JAR)
	cp $(TARGET)/offline_to_pdf.class $(TARGET)/fatjar2/
	$(JAR) cfe $@ offline_to_pdf -C $(TARGET)/fatjar2 .

run: $(TARGET)/offline.jar
	$(JAVA) -jar $<

run-pdf: $(TARGET)/offline_to_pdf.jar
	$(JAVA) -jar $<

clean:
	rm -rf $(TARGET)

commit:
	git add --all ; git commit

