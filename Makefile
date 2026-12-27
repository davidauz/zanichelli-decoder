TARGET      := target
SQLITE_VER  := 3.55.0.0
SNAPPY_VER  := 1.1.10.7

SQLITE_JAR  := sqlite-jdbc-$(SQLITE_VER).jar
SNAPPY_JAR  := snappy-java.jar

MAVEN       := https://repo1.maven.org/maven2

ifndef JAVA_HOME
$(warning Set JAVA_HOME environment variable)
endif

JAVA  := $(JAVA_HOME)/bin/java
JAVAC := $(JAVA_HOME)/bin/javac
JAR   := $(JAVA_HOME)/bin/jar

.PHONY: all run clean

all: $(TARGET)/offline.jar

$(SQLITE_JAR):
	curl -fL -o $@ $(MAVEN)/org/xerial/sqlite-jdbc/$(SQLITE_VER)/sqlite-jdbc-$(SQLITE_VER).jar

$(SNAPPY_JAR):
	curl -fL -o $@ $(MAVEN)/org/xerial/snappy/snappy-java/$(SNAPPY_VER)/snappy-java-$(SNAPPY_VER).jar

$(TARGET)/offline.jar: offline.java $(SQLITE_JAR) $(SNAPPY_JAR)
	mkdir -p $(TARGET)/fatjar
	$(JAVAC) --release 21 -cp .:$(SQLITE_JAR):$(SNAPPY_JAR) -d $(TARGET) $<
	cd $(TARGET)/fatjar && $(JAR) xf ../../$(SQLITE_JAR) && $(JAR) xf ../../$(SNAPPY_JAR)
	cp $(TARGET)/offline.class $(TARGET)/fatjar/
	$(JAR) cfe $@ offline -C $(TARGET)/fatjar .

run: $(TARGET)/offline.jar
	$(JAVA) -jar $<

clean:
	rm -rf $(TARGET)

commit:
	git add --all ; git commit

